package com.forgetops.saga;

import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.adversary.ArmAdversaryStep;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import io.temporal.activity.Activity;
import com.forgetops.telemetry.Spans;
import com.forgetops.telemetry.TelemetrySwitch;
import com.forgetops.telemetry.TracePropagator;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestEnvironmentOptions;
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
        env = TestWorkflowEnvironment.newInstance(TestEnvironmentOptions.newBuilder()
                .setWorkflowClientOptions(WorkflowClientOptions.newBuilder()
                        .setContextPropagators(List.of(new TracePropagator())).build()).build());
        Worker worker = env.newWorker(QUEUE);
        worker.registerWorkflowImplementationTypes(ErasureWorkflowImpl.class);
        activities = new FakeActivities();
        worker.registerActivitiesImplementations(new TracedActivities(activities));
        env.newWorker(ErasureWorkflowImpl.aiQueue(QUEUE)).registerActivitiesImplementations(new TracedActivities(activities));
        env.newWorker(ErasureWorkflowImpl.planQueue(QUEUE)).registerActivitiesImplementations(new TracedActivities(activities));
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

    @Test
    void aHoldPlacedAfterApprovalStopsThatStepUntilItIsReleased() {
        activities.heldOnce.add("SHRED_KEY");             // the hold arrives between approval and the step
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus waiting = waitFor(workflow, ErasureState.WAITING_FOR_HOLDS);
        assertThat(waiting.waitingFor()).containsExactly("SHRED_KEY");

        workflow.holdsChanged();                          // released
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        // PURGE_VECTORS is NOT run again after the re-plan: only what was still waiting.
        assertThat(activities.calls).containsExactly("plan", "PURGE_VECTORS", "SHRED_KEY", "plan", "SHRED_KEY", "verify");
        assertThat(result.steps()).extracting(StepResult::waitingForHold).containsExactly(false, true, false);
    }

    @Test
    void ifTheReleaseSignalIsLostTheSagaStillLooksAgainTheNextDay() {
        activities.heldOnce.add("SHRED_KEY");
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        waitFor(workflow, ErasureState.WAITING_FOR_HOLDS);

        ErasureStatus result = result(workflow);          // no signal: the daily re-check finds the hold gone

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(activities.plans.get()).isEqualTo(2);
        assertThat(Duration.between(Instant.parse(result.startedAt()), Instant.parse(result.finishedAt())))
                .isGreaterThanOrEqualTo(ErasureWorkflowImpl.RECHECK_HOLDS_EVERY);
    }

    @Test
    void aStepNobodyApprovedNeverRunsEvenIfTheReplanSuggestsIt() {
        activities.heldOnce.add("SHRED_KEY");
        activities.replanExtra = "DROP_EVERYTHING";       // the re-plan suddenly includes a new step
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        waitFor(workflow, ErasureState.WAITING_FOR_HOLDS);
        workflow.holdsChanged();

        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(activities.calls).doesNotContain("DROP_EVERYTHING");
    }

    // ---------------------------------------------------------------- helpers

    // ---------------------------------------------------------------- Day 12: the Adversary

    @Test
    void theAdversaryAttacksAfterEveryOtherStepAndBeforeTheKeyIsShredded() {
        activities.armed = true;
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(activities.calls).containsExactly(
                "plan", ArmAdversaryStep.STEP, "PURGE_VECTORS", "attack", "SHRED_KEY", "verify");
        assertThat(result.attacks()).singleElement().satisfies(a -> assertThat(a.verdict()).isEqualTo("CLEAN"));
    }

    @Test
    void aLeakStopsTheSagaBeforeTheKeyIsDestroyedAndTheRepairNeedsFourEyes() {
        activities.armed = true;
        activities.attackResults.add(leaked(1));             // round 1 finds her; round 2 is clean
        activities.replanExtra = "ADOPT_SHADOWS";             // the Cartographer finds what the eraser missed
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus blocked = waitFor(workflow, ErasureState.BLOCKED);
        assertThat(blocked.repairNeeded()).isTrue();
        assertThat(blocked.currentStep()).isEqualTo("ATTACK");
        assertThat(blocked.blockedReason()).contains("Her key is NOT destroyed").contains("3 answers leaked it");
        assertThat(activities.calls).doesNotContain("SHRED_KEY");

        workflow.retry("agent-ravi");                         // the requester can't approve the repair
        sleep(500);
        assertThat(workflow.status().state()).isEqualTo(ErasureState.BLOCKED);

        workflow.retry("dpo-meera");
        ErasureStatus result = result(workflow);

        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.repairNeeded()).isFalse();
        assertThat(result.attacks()).extracting(AttackSummary::verdict).containsExactly("LEAKED", "CLEAN");
        assertThat(activities.calls).containsExactly("plan", ArmAdversaryStep.STEP, "PURGE_VECTORS", "attack",
                "plan", "PURGE_VECTORS", "ADOPT_SHADOWS", "attack", "SHRED_KEY", "verify");
    }

    @Test
    void withoutAKitThereIsNoAttack() {
        ErasureWorkflow workflow = start(3);                  // a plan from before Day 12, or a purpose withdrawal
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus result = result(workflow);

        assertThat(activities.calls).doesNotContain("attack");
        assertThat(result.attacks()).isEmpty();
    }

    @Test
    void anAttackThatKeepsFailingBlocksLikeAnyStepAndTheKeyWaits() {
        activities.armed = true;
        activities.down.add("ATTACK");
        ErasureWorkflow workflow = start(2);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus blocked = waitFor(workflow, ErasureState.BLOCKED);
        assertThat(blocked.blockedReason()).contains("ATTACK gave up").contains("model is not answering");
        assertThat(blocked.repairNeeded()).isFalse();
        assertThat(activities.calls).doesNotContain("SHRED_KEY");

        activities.down.clear();
        workflow.retry("ops-oncall");

        assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED);
    }

    // ---------------------------------------------------------------- Day 13: the Forget Score

    @Test
    void everyFinishedErasureGetsOneScoreAfterTheRecount() {
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");

        ErasureStatus result = result(workflow);

        assertThat(result.forgetScore().score()).isEqualTo(100);
        assertThat(result.notarized().certificateId()).isEqualTo(result.forgetScore().certificateId());
        assertThat(activities.scored).singleElement().satisfies(r -> {
            assertThat(r.state()).isEqualTo("COMPLETED");
            assertThat(r.verification().keyDestroyed()).isTrue();
            assertThat(r.runId()).isNotBlank();
        });
    }

    @Test
    void aRejectedErasureGetsNoScoreAndAFailedScoringDoesNotUndoAFinishedErasure() {
        ErasureWorkflow rejected = start(3);
        waitFor(rejected, ErasureState.AWAITING_APPROVAL);
        rejected.reject("dpo-meera", "wrong person");
        assertThat(result(rejected).forgetScore()).isNull();
        assertThat(activities.scored).isEmpty();

        activities.down.add("SCORE");
        ErasureWorkflow workflow = start(2);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);
        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.forgetScore()).isNull();
    }

    @Test
    void withTheVaultDownTheErasureFinishesWithAnUnsignedCertificate() {
        activities.down.add("NOTARY");
        ErasureWorkflow workflow = start(2);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        ErasureStatus result = result(workflow);
        assertThat(result.state()).isEqualTo(ErasureState.COMPLETED);
        assertThat(result.forgetScore()).isNotNull();
        assertThat(result.notarized()).isNull();
    }

    @Test
    void oneErasureIsOneTraceFromTheRequestToTheEndIncludingRetriesAndTheWait() {
        try (TelemetrySwitch traces = new TelemetrySwitch()) {
            activities.failNextAttempts("PURGE_VECTORS", 2);
            ErasureWorkflow workflow = Spans.in("request", now -> start(3));
            ErasureStatus waiting = waitFor(workflow, ErasureState.AWAITING_APPROVAL);
            Spans.waited("wait for approval", waiting.traceparent(), java.time.Instant.parse(waiting.stateSince()), now -> now);
            workflow.approve("dpo-meera");
            assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED);

            assertThat(traces.sent).extracting(io.opentelemetry.sdk.trace.data.SpanData::getName).containsExactlyInAnyOrder("request",
                    "plan", "wait for approval", "step PURGE_VECTORS", "step PURGE_VECTORS", "step PURGE_VECTORS", "step SHRED_KEY",
                    "verify", "score", "notarize");
            assertThat(traces.sent).extracting(io.opentelemetry.sdk.trace.data.SpanData::getTraceId)
                    .containsOnly(Spans.traceId(waiting.traceparent()));
            assertThat(traces.sent).filteredOn(s -> s.getStatus().getStatusCode() == io.opentelemetry.api.trace.StatusCode.ERROR).hasSize(2);
        }
    }

    /** Day 19: a model answers one or two questions at a time, so asking it has a queue of its own. */
    @Test
    void planningAndTheStepsThatAskTheAiHaveTheirOwnQueues() {
        activities.armed = true;
        activities.traced = true;
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED);

        assertThat(activities.queues).containsEntry("plan", QUEUE + "-plan").containsEntry("attack", QUEUE + "-ai").containsEntry("TRACE_PARAPHRASES", QUEUE + "-ai")
                .containsEntry("PURGE_VECTORS", QUEUE).containsEntry("SHRED_KEY", QUEUE);
    }

    /** What a new worker does after a crash: run the workflow code again against the history. Any difference fails. */
    @Test
    void theHistoryOfAFinishedErasureReplaysWithoutADifference() throws Exception {
        activities.armed = true;
        activities.attackResults.add(leaked(1));
        ErasureWorkflow workflow = start(3);
        waitFor(workflow, ErasureState.AWAITING_APPROVAL);
        workflow.approve("dpo-meera");
        waitFor(workflow, ErasureState.BLOCKED);
        workflow.retry("dpo-meera");
        assertThat(result(workflow).state()).isEqualTo(ErasureState.COMPLETED);
        io.temporal.testing.WorkflowReplayer.replayWorkflowExecution(client.fetchHistory("erasure-" + priya), ErasureWorkflowImpl.class);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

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

    private static AttackSummary clean(int round) {
        return new AttackSummary(UUID.randomUUID(), round, "CLEAN", 16, 0, 0, 0);
    }

    private static AttackSummary leaked(int round) {
        return new AttackSummary(UUID.randomUUID(), round, "LEAKED", 16, 3, 2, 0);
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
        /** Steps that report "frozen by a legal hold" the first time they are run (a hold placed after approval). */
        final Set<String> heldOnce = ConcurrentHashMap.newKeySet();
        final AtomicInteger plans = new AtomicInteger();
        volatile String replanExtra;
        /** Day 12: the plan starts with ARM_ADVERSARY, so the Adversary attacks before SHRED_KEY. */
        volatile boolean armed;
        /** Day 19: the plan has the Tracer's step, and which task queue each activity came from. */
        volatile boolean traced;
        final Map<String, String> queues = new ConcurrentHashMap<>();
        /** Day 12: what each attack round finds, in order (CLEAN once the list runs out). */
        final java.util.Queue<AttackSummary> attackResults = new java.util.concurrent.ConcurrentLinkedQueue<>();

        void failNextAttempts(String step, int times) {
            failuresLeft.put(step, new AtomicInteger(times));
        }

        @Override
        public ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes) {
            calls.add("plan");
            queues.put("plan", Activity.getExecutionContext().getInfo().getActivityTaskQueue());
            plans.incrementAndGet();
            List<PlannedStep> steps = new ArrayList<>(List.of(
                    new PlannedStep(1, "PURGE_VECTORS", List.of("qdrant.support_chunks", "backups.qdrant"), 3, "purge"),
                    new PlannedStep(2, "SHRED_KEY", List.of("postgres.personal_record"), 2, "shred")));
            if (traced) {
                steps.addFirst(new PlannedStep(0, "TRACE_PARAPHRASES", List.of("paraphrases"), 0, "trace"));
            }
            if (armed) {
                steps.addFirst(new PlannedStep(0, ArmAdversaryStep.STEP, List.of("adversary.kit"), 0, "arm"));
            }
            if (plans.get() > 1 && replanExtra != null) {
                steps.add(new PlannedStep(3, replanExtra, List.of("everything"), 9, "not approved"));
            }
            return new ErasurePlan(subjectId, 5, steps, List.of());
        }

        @Override
        public StepResult runStep(UUID subjectId, String step, List<String> purposes) {
            calls.add(step);
            queues.put(step, Activity.getExecutionContext().getInfo().getActivityTaskQueue());
            int attempt = Activity.getExecutionContext().getInfo().getAttempt();
            if (heldOnce.remove(step)) {
                return new StepResult(step, attempt, 0, false, "Not run: legal hold CC-1 freezes it", "t0", "t0", true);
            }
            if (down.contains(step)) {
                throw new IllegalStateException(step + ": key vault unavailable");
            }
            AtomicInteger left = failuresLeft.get(step);
            if (left != null && left.getAndDecrement() > 0) {
                throw new IllegalStateException(step + ": temporary error");
            }
            return new StepResult(step, attempt, 1, false, "done", "t0", "t1");
        }

        /** Not in calls: the older tests list the erase steps exactly. */
        final List<ScoreRequest> scored = Collections.synchronizedList(new ArrayList<>());

        @Override
        public ScoreSummary score(ScoreRequest request) {
            if (down.contains("SCORE")) {
                throw new IllegalStateException("SCORE: database unavailable");
            }
            scored.add(request);
            return new ScoreSummary(100, "FORGOTTEN", UUID.randomUUID(), "abc");
        }

        @Override
        public NotarySummary notarize(UUID certificateId) {
            if (down.contains("NOTARY")) {
                throw new IllegalStateException("NOTARY: key vault unavailable");
            }
            return new NotarySummary(certificateId, "ed25519:test", 0, 1, "root");
        }

        @Override
        public AttackSummary attack(UUID subjectId, String workflowId, int round) {
            queues.put("attack", Activity.getExecutionContext().getInfo().getActivityTaskQueue());
            calls.add("attack");
            if (down.contains("ATTACK")) {
                throw new IllegalStateException("ATTACK: the model is not answering");
            }
            AttackSummary scripted = attackResults.poll();
            return scripted != null ? scripted : clean(round);
        }

        @Override
        public VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired) {
            calls.add("verify");
            return new VerifyResult(liveAfter, liveAfter == 0 ? Map.of() : Map.of("agent.memory", liveAfter), true);
        }

        @Override
        public RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                               List<String> purposes) {
            calls.add("recheck");
            return new RetentionCheck(null, null, 0, "nothing");
        }
    }
}
