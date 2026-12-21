package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.ErasureRequest;
import com.forgetops.saga.ErasureModel.ErasureState;
import com.forgetops.saga.ErasureModel.ErasureStatus;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.TemporalFailure;
import io.temporal.workflow.Workflow;
import org.slf4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The forward-only erasure saga.
 *
 * A classic saga undoes earlier steps when a later one fails ("compensation"). Erasure can't
 * do that: you cannot un-destroy a key or un-purge a vector, and you wouldn't want to. So this
 * saga only ever moves FORWARD: each step is retried until it succeeds, and if it keeps
 * failing the saga stops in BLOCKED and waits for a human to fix the cause and say "retry".
 * It never rolls back and never leaves a person half-erased without telling anyone.
 *
 * Rules for this class (Temporal replays it after a crash, so it must be deterministic):
 * no I/O, no Instant.now(), no random, no threads. Time comes from Workflow.currentTimeMillis().
 */
public class ErasureWorkflowImpl implements ErasureWorkflow {

    private static final Logger log = Workflow.getLogger(ErasureWorkflowImpl.class);

    private String workflowId;
    private ErasureRequest request;
    private ErasureState state = ErasureState.PLANNING;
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

    @Override
    public ErasureStatus erase(ErasureRequest request) {
        this.request = request;
        this.workflowId = Workflow.getInfo().getWorkflowId();
        this.startedAt = now();
        ErasureActivities activities = Workflow.newActivityStub(ErasureActivities.class, activityOptions(request));

        // 1. Dry run: work out what WOULD be erased. Nothing is touched yet.
        plan = activities.plan(request.subjectId());

        // 2. Stop and wait for a human decision (this wait survives crashes and restarts).
        state = ErasureState.AWAITING_APPROVAL;
        boolean decided = Workflow.await(Duration.ofSeconds(request.approvalTimeoutSeconds()),
                () -> approvedBy != null || rejectedBy != null);
        if (!decided) {
            state = ErasureState.EXPIRED;
            return finish();
        }
        if (rejectedBy != null) {
            state = ErasureState.REJECTED;
            return finish();
        }

        // 3. Erase, step by step, in the planned order. Forward only.
        state = ErasureState.ERASING;
        for (PlannedStep step : plan.steps()) {
            runUntilDone(activities, step.step());
        }
        currentStep = null;

        // 4. Don't trust the steps' own reports: recount what is still LIVE.
        state = ErasureState.VERIFYING;
        verification = activities.verify(request.subjectId());
        state = verification.liveCopies() == 0 && verification.keyDestroyed()
                ? ErasureState.COMPLETED
                : ErasureState.COMPLETED_WITH_GAPS;
        return finish();
    }

    /** Temporal already retries a failing step (with backoff). If it gives up, we wait for a human. */
    private void runUntilDone(ErasureActivities activities, String step) {
        currentStep = step;
        while (true) {
            try {
                steps.add(activities.runStep(request.subjectId(), step));
                return;
            } catch (ActivityFailure failure) {
                state = ErasureState.BLOCKED;
                blockedReason = step + " gave up after its retries: " + reason(failure);
                log.warn("Erasure {} is BLOCKED: {}", workflowId, blockedReason);
                retryRequested = false;
                Workflow.await(() -> retryRequested);
                retryRequested = false;
                blockedReason = null;
                state = ErasureState.ERASING;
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
        log.info("Retry of {} requested by {}", currentStep, by);
        retryRequested = true;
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
                finishedAt);
    }

    private ErasureStatus finish() {
        finishedAt = now();
        log.info("Erasure {} finished: {}", workflowId, state);
        return status();
    }

    private static ActivityOptions activityOptions(ErasureRequest request) {
        return ActivityOptions.newBuilder()
                .setStartToCloseTimeout(Duration.ofSeconds(request.stepTimeoutSeconds()))
                .setHeartbeatTimeout(Duration.ofSeconds(request.heartbeatTimeoutSeconds()))
                .setRetryOptions(RetryOptions.newBuilder()
                        .setInitialInterval(Duration.ofSeconds(1))
                        .setBackoffCoefficient(2.0)
                        .setMaximumInterval(Duration.ofSeconds(20))
                        .setMaximumAttempts(request.maxAttempts())
                        // A bad argument will not fix itself, so don't waste retries on it.
                        .setDoNotRetry(IllegalArgumentException.class.getName())
                        .build())
                .build();
    }

    private static String reason(ActivityFailure failure) {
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
