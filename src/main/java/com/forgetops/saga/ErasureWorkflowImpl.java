package com.forgetops.saga;

import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.adversary.ArmAdversaryStep;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.Retained;
import com.forgetops.saga.ErasureModel.RetentionRequest;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import com.forgetops.telemetry.Spans;
import com.forgetops.tracer.TracerStep;
import io.temporal.activity.ActivityOptions;
import io.temporal.api.enums.v1.ParentClosePolicy;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.TemporalFailure;
import io.temporal.workflow.Async;
import io.temporal.workflow.ChildWorkflowOptions;
import io.temporal.workflow.Workflow;
import org.slf4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The forward-only erasure saga.
 *
 * A classic saga undoes earlier steps when a later one fails ("compensation"). Erasure can't
 * do that: you cannot un-destroy a key or un-purge a vector, and you wouldn't want to. So this
 * saga only ever moves FORWARD: each step is retried until it succeeds, and if it keeps
 * failing the saga stops in BLOCKED and waits for a human to fix the cause and say "retry".
 * It never rolls back and never leaves a person half-erased without telling anyone.
 *
 * Day 10: Counsel decides per store and purpose. Steps over a store under a legal hold are
 * DEFERRED: everything else runs, then the saga waits (WAITING_FOR_HOLDS) until a hold is released,
 * re-plans, and runs only steps a human already approved. Copies the law says to keep are left to a
 * retention timer (a child workflow that outlives this one), which erases them when the period ends.
 *
 * Rules for this class (Temporal replays it after a crash, so it must be deterministic):
 * no I/O, no Instant.now(), no random, no threads. Time comes from Workflow.currentTimeMillis().
 */
public class ErasureWorkflowImpl implements ErasureWorkflow {

    private static final Logger log = Workflow.getLogger(ErasureWorkflowImpl.class);

    private String workflowId;
    private ErasureRequest request;
    private ErasureState state = ErasureState.PLANNING;
    private String stateSince;
    private String traceparent;
    private ErasurePlan plan;
    private String approvedBy;
    private String rejectedBy;
    private String rejectionReason;
    private boolean retryRequested;
    private String currentStep;
    private String blockedReason;
    private final List<StepResult> steps = new ArrayList<>();
    private VerifyResult verification;
    private String startedAt;
    private String finishedAt;
    private boolean holdsChanged;
    private final Set<String> waitingFor = new TreeSet<>();
    private final List<String> retentionWorkflows = new ArrayList<>();
    private final List<AttackSummary> attacks = new ArrayList<>();
    private boolean repairNeeded;
    private boolean attacked;
    private ScoreSummary forgetScore;
    private NotarySummary notarized;

    /** Steps that ask the AI model. */
    private static final Set<String> AI_STEPS = Set.of(TracerStep.STEP);
    private ErasureActivities ai;
    private ErasureActivities planning;

    private ErasureActivities lane(String queue) {
        return Workflow.newActivityStub(ErasureActivities.class,
                ActivityOptions.newBuilder(activityOptions(request)).setTaskQueue(queue).build());
    }

    private static String taskQueue() {
        return Workflow.getInfo().getTaskQueue();
    }

    static String planQueue(String taskQueue) {
        return taskQueue + "-plan";
    }

    static String aiQueue(String taskQueue) {
        return taskQueue + "-ai";
    }

    /** If a "hold released" signal is ever lost, the saga still looks again once a day. */
    static final Duration RECHECK_HOLDS_EVERY = Duration.ofHours(24);

    @Override
    public ErasureStatus erase(ErasureRequest request) {
        this.request = request;
        this.workflowId = Workflow.getInfo().getWorkflowId();
        this.startedAt = now();
        this.stateSince = startedAt;
        this.traceparent = Spans.traceparent();         // Day 18: comes from the workflow's header, so a replay sees the same
        ErasureActivities activities = Workflow.newActivityStub(ErasureActivities.class, activityOptions(request));
        ai = activities;
        planning = Workflow.getVersion("plan-lane", Workflow.DEFAULT_VERSION, 1) < 1 ? activities : lane(planQueue(taskQueue()));

        // 1. Dry run: work out what WOULD be erased. Nothing is touched yet.
        plan = planning.plan(request.subjectId(), request.kindOrDefault(), request.purposesOrEmpty());

        // 2. Stop and wait for a human decision (this wait survives crashes and restarts).
        to(ErasureState.AWAITING_APPROVAL);
        boolean decided = Workflow.await(Duration.ofSeconds(request.approvalTimeoutSeconds()),
                () -> approvedBy != null || rejectedBy != null);
        if (!decided) {
            to(ErasureState.EXPIRED);
            return finish();
        }
        if (rejectedBy != null) {
            to(ErasureState.REJECTED);
            return finish();
        }

        // 3. Erase, step by step, in the planned order. Forward only.
        //    Only steps a human approved ever run: the plan's steps, plus the ones it deferred for a hold.
        //    Day 12: just before SHRED_KEY, the Adversary attacks (version-gated: older runs replay unchanged).
        int adversaryVersion = Workflow.getVersion("adversary-before-shred", Workflow.DEFAULT_VERSION, 1);
        //    Day 19: steps that ask the AI model wait in their own queue (version-gated as well).
        if (Workflow.getVersion("ai-lane", Workflow.DEFAULT_VERSION, 1) >= 1) {
            ai = lane(aiQueue(taskQueue()));
        }
        to(ErasureState.ERASING);
        Set<String> approved = new HashSet<>();
        plan.steps().forEach(s -> approved.add(s.step()));
        deferredSteps(plan).forEach(s -> approved.add(s.step()));
        Set<String> done = new HashSet<>();
        deferredSteps(plan).forEach(s -> waitingFor.add(s.step()));
        ErasurePlan latest = plan;
        List<PlannedStep> pending = plan.steps();
        while (true) {
            for (PlannedStep step : pending) {
                if (KeyShredEraser.STEP.equals(step.step()) && armed(adversaryVersion, done)) {
                    attackUntilClean(activities, approved, done);
                }
                StepResult result = runUntilDone(activities, step);
                if (result.waitingForHold()) {
                    waitingFor.add(step.step());        // a hold arrived after approval
                } else {
                    done.add(step.step());
                    waitingFor.remove(step.step());
                }
            }
            currentStep = null;
            if (waitingFor.isEmpty()) {
                break;
            }
            // 3b. Day 10: everything allowed is done. Wait for a hold to be released, then plan again.
            to(ErasureState.WAITING_FOR_HOLDS);
            Workflow.await(RECHECK_HOLDS_EVERY, () -> holdsChanged);
            holdsChanged = false;
            latest = planning.plan(request.subjectId(), request.kindOrDefault(), request.purposesOrEmpty());
            pending = latest.steps().stream()
                    .filter(s -> approved.contains(s.step()) && !done.contains(s.step()))
                    .toList();
            waitingFor.clear();
            deferredSteps(latest).stream().map(PlannedStep::step)
                    .filter(s -> approved.contains(s) && !done.contains(s))
                    .forEach(waitingFor::add);
            to(ErasureState.ERASING);
        }

        // 3c. Day 12: no key to shred (or it was deferred and never came): the Adversary still gets its turn.
        if (armed(adversaryVersion, done)) {
            attackUntilClean(activities, approved, done);
        }

        // 4. Don't trust the steps' own reports: recount what is still LIVE that should be gone.
        to(ErasureState.VERIFYING);
        verification = activities.verify(request.subjectId(), request.kindOrDefault(), request.purposesOrEmpty(),
                approved.contains(KeyShredEraser.STEP));

        // 5. Day 10: copies the law says to keep get a timer that outlives this workflow.
        List<Retained> retained = latest.retained() == null ? List.of() : latest.retained();
        if (!retained.isEmpty()) {
            startRetentionTimer(retained);
        }
        if (!verification.clean()) {
            to(ErasureState.COMPLETED_WITH_GAPS);
        } else {
            to(retained.isEmpty() ? ErasureState.COMPLETED : ErasureState.COMPLETED_WITH_RETENTION);
        }

        // 6. Day 13: one Forget Score per erasure, in its certificate (version-gated like the attack).
        if (Workflow.getVersion("forget-score", Workflow.DEFAULT_VERSION, 1) >= 1) {
            certify(activities);
        }
        // 7. Day 14: sign that certificate and put it in the transparency log.
        if (Workflow.getVersion("notary", Workflow.DEFAULT_VERSION, 1) >= 1 && forgetScore != null) {
            notarize(activities);
        }
        return finish();
    }

    /** The erasure itself is done: if scoring keeps failing, finish without a score rather than look unfinished. */
    private void certify(ErasureActivities activities) {
        try {
            forgetScore = activities.score(new ScoreRequest(request.subjectId(), workflowId,
                    Workflow.getInfo().getRunId(), request.kindOrDefault(), request.purposesOrEmpty(), state.name(),
                    verification, startedAt));
        } catch (ActivityFailure failure) {
            log.error("Erasure {} is finished but has no certificate: {}", workflowId, reason(failure));
        }
    }

    /** The vault may be down: the certificate then stays unsigned until POST /api/v1/log/pending. */
    private void notarize(ErasureActivities activities) {
        try {
            notarized = activities.notarize(forgetScore.certificateId());
        } catch (ActivityFailure failure) {
            log.error("Certificate {} is not signed yet: {}", forgetScore.certificateId(), reason(failure));
        }
    }

    /**
     * One child workflow per person, "retention-{subjectId}". ABANDON: it keeps running after this
     * erasure finishes. We wait until it has really started, otherwise finishing first could lose it.
     */
    private void startRetentionTimer(List<Retained> retained) {
        String id = RetentionWorkflowImpl.workflowId(request.subjectId());
        RetentionWorkflow timer = Workflow.newChildWorkflowStub(RetentionWorkflow.class,
                ChildWorkflowOptions.newBuilder()
                        .setWorkflowId(id)
                        .setParentClosePolicy(ParentClosePolicy.PARENT_CLOSE_POLICY_ABANDON)
                        .build());
        Async.function(timer::retain, new RetentionRequest(request.subjectId(), request.kindOrDefault(),
                request.purposesOrEmpty(), retained, workflowId, request.stepTimeoutSeconds(),
                request.heartbeatTimeoutSeconds(), request.maxAttempts()));
        try {
            Workflow.getWorkflowExecution(timer).get();
            retentionWorkflows.add(id);
        } catch (RuntimeException alreadyRunning) {
            // An earlier request already started her timer; it keeps covering the copies it knows.
            log.warn("Retention timer {} not started: {}", id, alreadyRunning.getMessage());
            retentionWorkflows.add(id + " (already running)");
        }
    }

    private static List<PlannedStep> deferredSteps(ErasurePlan plan) {
        return plan.deferredSteps() == null ? List.of() : plan.deferredSteps();
    }

    private boolean armed(int adversaryVersion, Set<String> done) {
        return adversaryVersion >= 1 && !attacked && done.contains(ArmAdversaryStep.STEP);
    }

    /**
     * Day 12: attack; if her data turns up, stop BEFORE the key is destroyed (the key is what lets us still
     * find her). A retry, by an approver who did not request this erasure, re-plans: the Cartographer hunts
     * the copies that were missed, their steps run, and the Adversary attacks again. Until it finds nothing.
     */
    private void attackUntilClean(ErasureActivities activities, Set<String> approved, Set<String> done) {
        AttackSummary result = attackOnce(activities, attacks.size() + 1);
        while (result.blocking()) {
            to(ErasureState.BLOCKED);
            repairNeeded = true;
            blockedReason = ("The Adversary found her data (round %d: %d answers leaked it, %d times it was still in reach of the AI or in the vector index or a trained model). "
                    + "Her key is NOT destroyed. Retry re-plans and erases what was missed; it needs an approver who "
                    + "did not request this erasure.").formatted(result.round(), result.leaks(), result.exposures());
            log.warn("Erasure {} is BLOCKED: {}", workflowId, blockedReason);
            retryRequested = false;
            Workflow.await(() -> retryRequested);
            retryRequested = false;
            repairNeeded = false;
            blockedReason = null;
            to(ErasureState.ERASING);
            ErasurePlan repair = planning.plan(request.subjectId(), request.kindOrDefault(), request.purposesOrEmpty());
            for (PlannedStep step : repair.steps()) {
                if (KeyShredEraser.STEP.equals(step.step()) || ArmAdversaryStep.STEP.equals(step.step())) {
                    continue;
                }
                approved.add(step.step());              // the four-eyes retry approved the repair
                StepResult r = runUntilDone(activities, step);
                if (!r.waitingForHold()) {
                    done.add(step.step());
                }
            }
            result = attackOnce(activities, attacks.size() + 1);
        }
        attacked = true;
        currentStep = null;
    }

    /** One attack round; if the attack itself keeps failing (the model is down), wait for a human like any step. */
    private AttackSummary attackOnce(ErasureActivities activities, int round) {
        currentStep = "ATTACK";
        while (true) {
            try {
                AttackSummary summary = ai.attack(request.subjectId(), workflowId, round);
                attacks.add(summary);
                return summary;
            } catch (ActivityFailure failure) {
                to(ErasureState.BLOCKED);
                blockedReason = "ATTACK gave up after its retries: " + reason(failure);
                log.warn("Erasure {} is BLOCKED: {}", workflowId, blockedReason);
                retryRequested = false;
                Workflow.await(() -> retryRequested);
                retryRequested = false;
                blockedReason = null;
                to(ErasureState.ERASING);
            }
        }
    }

    /** Temporal already retries a failing step (with backoff). If it gives up, we wait for a human. */
    private StepResult runUntilDone(ErasureActivities activities, PlannedStep step) {
        currentStep = step.step();
        while (true) {
            try {
                StepResult result = (AI_STEPS.contains(step.step()) ? ai : activities).runStep(request.subjectId(), step.step(), step.purposes());
                steps.add(result);
                return result;
            } catch (ActivityFailure failure) {
                to(ErasureState.BLOCKED);
                blockedReason = step.step() + " gave up after its retries: " + reason(failure);
                log.warn("Erasure {} is BLOCKED: {}", workflowId, blockedReason);
                retryRequested = false;
                Workflow.await(() -> retryRequested);
                retryRequested = false;
                blockedReason = null;
                to(ErasureState.ERASING);
            }
        }
    }

    @Override
    public void approve(String by) {
        if (state != ErasureState.AWAITING_APPROVAL || approvedBy != null || rejectedBy != null) {
            log.warn("Ignoring approval by {}: erasure is {}", by, state);
            return;
        }
        if (by == null || by.equalsIgnoreCase(request.requestedBy())) {
            log.warn("Ignoring approval by {}: the requester cannot approve their own erasure", by);
            return;
        }
        approvedBy = by;
    }

    @Override
    public void reject(String by, String reason) {
        if (state != ErasureState.AWAITING_APPROVAL || approvedBy != null || rejectedBy != null) {
            log.warn("Ignoring rejection by {}: erasure is {}", by, state);
            return;
        }
        rejectedBy = by;
        rejectionReason = reason;
    }

    @Override
    public void retry(String by) {
        if (state != ErasureState.BLOCKED) {
            log.warn("Ignoring retry by {}: erasure is {}", by, state);
            return;
        }
        if (repairNeeded && (by == null || by.equalsIgnoreCase(request.requestedBy()))) {
            log.warn("Ignoring retry by {}: a repair after the Adversary's findings needs four eyes", by);
            return;
        }
        log.info("Retry of {} requested by {}", currentStep, by);
        retryRequested = true;
    }

    @Override
    public void holdsChanged() {
        holdsChanged = true;
    }

    @Override
    public ErasureStatus status() {
        return new ErasureStatus(
                workflowId,
                request == null ? null : request.subjectId(),
                state,
                request == null ? null : request.requestedBy(),
                request == null ? null : request.reason(),
                plan,
                approvedBy != null ? approvedBy : rejectedBy,
                rejectionReason,
                currentStep,
                blockedReason,
                List.copyOf(steps),
                verification,
                startedAt,
                finishedAt,
                List.copyOf(waitingFor),
                List.copyOf(retentionWorkflows),
                List.copyOf(attacks),
                repairNeeded,
                forgetScore,
                notarized,
                stateSince,
                traceparent);
    }

    private void to(ErasureState next) {
        state = next;
        stateSince = now();
    }

    private ErasureStatus finish() {
        finishedAt = now();
        log.info("Erasure {} finished: {}", workflowId, state);
        return status();
    }

    static ActivityOptions activityOptions(ErasureRequest request) {
        return activityOptions(request.stepTimeoutSeconds(), request.heartbeatTimeoutSeconds(), request.maxAttempts());
    }

    static ActivityOptions activityOptions(long stepTimeoutSeconds, long heartbeatTimeoutSeconds, int maxAttempts) {
        return ActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(stepTimeoutSeconds))
                .setHeartbeatTimeout(Duration.ofSeconds(heartbeatTimeoutSeconds))
                .setRetryOptions(RetryOptions.newBuilder()
                        .setInitialInterval(Duration.ofSeconds(1))
                        .setBackoffCoefficient(2.0)
                        .setMaximumInterval(Duration.ofSeconds(20))
                        .setMaximumAttempts(maxAttempts)
                        // A bad argument will not fix itself, so don't waste retries on it.
                        .setDoNotRetry(IllegalArgumentException.class.getName())
                        .build())
                .build();
    }

    static String reason(ActivityFailure failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof TemporalFailure temporal) {
            return temporal.getOriginalMessage();
        }
        return String.valueOf(cause);
    }

    private static String now() {
        return Instant.ofEpochMilli(Workflow.currentTimeMillis()).toString();
    }
}
