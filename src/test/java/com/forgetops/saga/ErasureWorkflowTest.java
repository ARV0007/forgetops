package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import io.temporal.activity.Activity;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * The saga's decisions, tested on Temporal's in-memory server. Activities are fakes here, so
 * these tests are only about the workflow: order, approval, retries, BLOCKED, never undo.
 * Time skipping lets a 7-day approval window pass in milliseconds.
 */
class ErasureWorkflowTest {

    private static final String QUEUE = "erasure-test";
    private static final long SEVEN_DAYS = Duration.ofDays(7).toSeconds();

    private TestWorkflowEnvironment env;
    private WorkflowClient client;
    private FakeActivities activities;
    private final UUID priya = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        env = TestWorkflowEnvironment.newInstance();
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class);
        activities = new FakeActivities();
        worker.registerActivitiesImplementations(activities);
        env.start();
        client = env.getWorkflowClient();
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    @Test
    void theDryRunTouchesNothingUntilSomeoneApproves() {
        ErasureWorkflow workflow = start(3);

        ErasureStatus status = waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        assertThat(status.plan().steps()).extracting(PlannedStep::step).containsExactly("PURGE_VECTORS", "SHRED_KEY");
        assertThat(activities.calls).containsExactly("plan");   // planned, nothing erased
    }

    @Test
    void anApprovedErasureRunsEveryStepInOrderAndShredsTheKeyLast() {
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.decidedBy()).isEqualTo("dpo-meera");
        assertThat(activities.calls).containsExactly("plan", "PURGE_VECTORS", "SHRED_KEY", "verify");
        assertThat(result.steps()).extracting(StepResult::step).containsExactly("PURGE_VECTORS", "SHRED_KEY");
    }

    @Test
    void theRequesterCannotApproveTheirOwnErasure() {
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("agent-ravi");                        // the requester: ignored
        workflow.reject("dpo-meera", "Needs ID verification first");
        ErasureStatus result = result(workflow);

        // If Ravi's approval had counted, it came first and the erasure would have run.
        assertThat(result.state()).isEqualTo(ErasureState.REJECTED);
        assertThat(result.decidedBy()).isEqualTo("dpo-meera");
        assertThat(activities.calls).containsExactly("plan");
    }

    @Test
    void aRejectedErasureTouchesNothing() {
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.reject("dpo-meera", "Legal hold: open fraud case");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.REJECTED);
        assertThat(result.rejectionReason()).isEqualTo("Legal hold: open fraud case");
        assertThat(result.steps()).isEmpty();
        assertThat(activities.calls).containsExactly("plan");
    }

    @Test
    void anUnansweredRequestExpiresAfterTheApprovalWindow() {
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        ErasureStatus result = result(workflow);   // waiting for the result lets time skip ahead

        assertThat(result.state()).isEqualTo(ErasureState.EXPIRED);
        assertThat(Duration.between(Instant.parse(result.startedAt()), Instant.parse(result.finishedAt())))
                .isGreaterThanOrEqualTo(Duration.ofDays(7));
        assertThat(activities.calls).containsExactly("plan");
    }

    @Test
    void temporaryFailuresAreRetriedForwardNeverUndone() {
        activities.failNextAttempts("PURGE_VECTORS", 2);   // Qdrant hiccups twice
        ErasureWorkflow workflow = start(5);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.steps().get(0).attempt()).isEqualTo(3);
        assertThat(activities.calls).containsExactly(
                "plan", "PURGE_VECTORS", "PURGE_VECTORS", "PURGE_VECTORS", "SHRED_KEY", "verify");
    }

    @Test
    void aStepThatKeepsFailingBlocksUntilAHumanSaysRetry() {
        activities.down.add("SHRED_KEY");                  // the key vault is down for a long time
        ErasureWorkflow workflow = start(2);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus blocked = waitFor(workflow, ErasureState.BLOCKED);
        assertThat(blocked.currentStep()).isEqualTo("SHRED_KEY");
        assertThat(blocked.blockedReason()).contains("key vault unavailable");
        assertThat(blocked.steps()).extracting(StepResult::step).containsExactly("PURGE_VECTORS"); // kept, not undone

        activities.down.clear();                           // someone fixed the key vault
        workflow.retry("ops-oncall");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.steps()).extracting(StepResult::step).containsExactly("PURGE_VECTORS", "SHRED_KEY");
    }

    @Test
    void copiesLeftInStoresWithoutAnEraserMeanCompletedWithGaps() {
        activities.liveAfter = 6;
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);

        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED_WITH_GAPS);
        assertThat(result.verification().liveCopies()).isEqualTo(6);
    }

    // ---------------------------------------------------------------- helpers

    private ErasureWorkflow start(int maxAttempts) {
        ErasureWorkflow workflow = client.newWorkflowStub(ErasureWorkflow.class, WorkflowOptions.newBuilder()
                .setWorkflowId("erasure-" + priya)
                .setTaskQueue(QUEUE)
                .build());
        WorkflowClient.start(workflow::erase,
                new ErasureRequest(priya, "agent-ravi", "Customer asked to be forgotten", SEVEN_DAYS, 60, 30, maxAttempts));
        return workflow;
    }

    /** Polls the query (real time; Temporal's test clock does not move while we poll). */
    private static ErasureStatus waitFor(ErasureWorkflow workflow, ErasureState state) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        ErasureStatus last = null;
        while (System.nanoTime() < deadline) {
            try {
                last = workflow.status();
                if (last.state() == state) {
                    return last;
                }
            } catch (RuntimeException notReadyYet) {
                // the first workflow task may not have run yet
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return fail("Workflow never reached " + state + "; last status: " + last);
    }

    private static ErasureStatus result(ErasureWorkflow workflow) {
        return WorkflowStub.fromTyped(workflow).getResult(ErasureStatus.class);
    }

    /** Records every call; can fail a step a few times, or keep failing it while "down". */
    static class FakeActivities implements ErasureActivities {

        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final Set<String> down = ConcurrentHashMap.newKeySet();
        final Map<String, AtomicInteger> failuresLeft = new ConcurrentHashMap<>();
        volatile int liveAfter = 0;

        void failNextAttempts(String step, int times) {
            failuresLeft.put(step, new AtomicInteger(times));
        }

        @Override
        public ErasurePlan plan(UUID subjectId) {
            calls.add("plan");
            return new ErasurePlan(subjectId, 5, List.of(
                    new PlannedStep(1, "PURGE_VECTORS", List.of("qdrant.support_chunks", "backups.qdrant"), 3, "purge"),
                    new PlannedStep(2, "SHRED_KEY", List.of("postgres.personal_record"), 2, "shred")),
                    List.of());
        }

        @Override
        public StepResult runStep(UUID subjectId, String step) {
            calls.add(step);
            int attempt = Activity.getExecutionContext().getInfo().getAttempt();
            if (down.contains(step)) {
                throw new IllegalStateException(step + ": key vault unavailable");
            }
            AtomicInteger left = failuresLeft.get(step);
            if (left != null && left.getAndDecrement() > 0) {
                throw new IllegalStateException(step + ": temporary error");
            }
            return new StepResult(step, attempt, 1, false, "done", "t0", "t1");
        }

        @Override
        public VerifyResult verify(UUID subjectId) {
            calls.add("verify");
            return new VerifyResult(liveAfter, liveAfter == 0 ? Map.of() : Map.of("agent.memory", liveAfter), true);
        }
    }
}
