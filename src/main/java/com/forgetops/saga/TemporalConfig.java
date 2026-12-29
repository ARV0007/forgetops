package com.forgetops.saga;

import com.forgetops.telemetry.TracePropagator;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.Worker;
import io.temporal.worker.WorkerFactory;
import io.temporal.worker.WorkerFactoryOptions;
import io.temporal.worker.WorkerOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Wires the app to Temporal. The app plays two roles at once:
 *  - CLIENT: starts erasure workflows, sends signals, asks queries (ErasureService)
 *  - WORKER: polls the task queue and runs the workflow code and the activities
 * In production these are often separate deployments; for us one process is enough.
 */
@Configuration
public class TemporalConfig {

    /** The gRPC connection to the Temporal server (lazy: connects on first use). */
    @Bean(destroyMethod = "shutdown")
    WorkflowServiceStubs workflowServiceStubs(SagaProperties props) {
        return WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder()
                .setTarget(props.temporalTarget())
                .build());
    }

    @Bean
    WorkflowClient workflowClient(WorkflowServiceStubs stubs, SagaProperties props) {
        return WorkflowClient.newInstance(stubs, WorkflowClientOptions.newBuilder()
                .setNamespace(props.namespace())
                .setContextPropagators(List.of(new TracePropagator()))      // Day 18: one trace per erasure
                .build());
    }

    private static WorkerOptions atMost(int activities) {
        return WorkerOptions.newBuilder().setMaxConcurrentActivityExecutionSize(Math.max(1, activities)).build();
    }

    /**
     * The worker. start() checks that Temporal is reachable, so the app fails fast at boot
     * if the Temporal container isn't running (better than failing on the first erasure).
     */
    @Bean(initMethod = "start", destroyMethod = "shutdown")
    WorkerFactory workerFactory(WorkflowClient client, ErasureActivitiesImpl activities, SagaProperties props) {
        // Day 19: keep every running erasure in memory. Beyond this number (600 by default) each status question
        // replays a whole history. A waiting workflow is a waiting thread, so they are virtual ones, which cost little.
        WorkerFactory factory = WorkerFactory.newInstance(client, WorkerFactoryOptions.newBuilder()
                .setWorkflowCacheSize(props.workflowsInMemory())
                .setMaxWorkflowThreadCount(props.workflowsInMemory() * 2)
                .setUsingVirtualWorkflowThreads(true)
                .build());
        TracedActivities traced = new TracedActivities(activities);
        Worker worker = factory.newWorker(props.taskQueue(), atMost(props.parallelSteps()));
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class, RetentionWorkflowImpl.class);
        worker.registerActivitiesImplementations(traced);
        // Day 19: steps that ask the AI model get their own, narrow lane. A model answers one or two questions at a
        // time, so 100 steps at once would only wait inside their 10-minute limit and fail. Here they wait in
        // Temporal's queue instead, where waiting costs nothing and no clock is running.
        factory.newWorker(ErasureWorkflowImpl.aiQueue(props.taskQueue()), atMost(props.parallelAiSteps()))
                .registerActivitiesImplementations(traced);
        // And planning: a person is looking at the screen, so it doesn't stand in line behind the background work.
        factory.newWorker(ErasureWorkflowImpl.planQueue(props.taskQueue()), atMost(props.parallelPlans()))
                .registerActivitiesImplementations(traced);
        return factory;
    }
}
