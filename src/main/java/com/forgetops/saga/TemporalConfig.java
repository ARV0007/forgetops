package com.forgetops.saga;

import com.forgetops.telemetry.TracePropagator;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.Worker;
import io.temporal.worker.WorkerFactory;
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

    /**
     * The worker. start() checks that Temporal is reachable, so the app fails fast at boot
     * if the Temporal container isn't running (better than failing on the first erasure).
     */
    @Bean(initMethod = "start", destroyMethod = "shutdown")
    WorkerFactory workerFactory(WorkflowClient client, ErasureActivitiesImpl activities, SagaProperties props) {
        WorkerFactory factory = WorkerFactory.newInstance(client);
        Worker worker = factory.newWorker(props.taskQueue());
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class, RetentionWorkflowImpl.class);
        worker.registerActivitiesImplementations(new TracedActivities(activities));
        return factory;
    }
}
