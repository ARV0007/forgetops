package com.forgetops.saga;

import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.PolicyEngine;
import com.forgetops.saga.ErasureModel.Retained;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.RetentionItem;
import com.forgetops.saga.ErasureModel.RetentionRequest;
import com.forgetops.saga.ErasureModel.RetentionStatus;
import com.forgetops.saga.ErasureModel.StepResult;
import io.temporal.failure.ActivityFailure;
import io.temporal.workflow.Workflow;
import org.slf4j.Logger;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * For each retained group, earliest end first:
 *   sleep until the day after retainUntil (Indian time)
 *   ask Counsel again with TODAY's policy and holds:
 *     still RETAIN (the policy got longer, or an appeal extended it) -> sleep until the new date
 *     HOLD   -> wait for the hold to be released (or look again tomorrow)
 *     ERASE  -> run the store's step for that purpose only
 *     nothing left / KEEP -> done, nothing to do
 * The decision is always taken at wake-up time, never trusted from years ago.
 *
 * Deterministic like every workflow: time only from Workflow.currentTimeMillis().
 */
public class RetentionWorkflowImpl implements RetentionWorkflow {

    private static final Logger log = Workflow.getLogger(RetentionWorkflowImpl.class);
    static final Duration RECHECK_EVERY = Duration.ofHours(24);
    static final Duration CLOCK_SKEW_PAUSE = Duration.ofHours(1);

    public static String workflowId(UUID subjectId) {
        return "retention-" + subjectId;
    }

    private RetentionRequest request;
    private String workflowId;
    private String state = "STARTING";
    private final List<RetentionItem> items = new ArrayList<>();
    private boolean holdsChanged;
    private String startedAt;
    private String finishedAt;

    @Override
    public RetentionStatus retain(RetentionRequest request) {
        this.request = request;
        this.workflowId = Workflow.getInfo().getWorkflowId();
        this.startedAt = now();
        ErasureActivities activities = Workflow.newActivityStub(ErasureActivities.class,
                ErasureWorkflowImpl.activityOptions(request.stepTimeoutSeconds(), request.heartbeatTimeoutSeconds(),
                        request.maxAttempts()));
        List<Retained> ordered = request.items().stream()
                .sorted(Comparator.comparing(Retained::retainUntil).thenComparing(Retained::store))
                .toList();
        for (Retained r : ordered) {
            items.add(new RetentionItem(r.store(), r.purpose(), r.retainUntil(), wakesAt(r.retainUntil()),
                    r.step() == null ? "NO_ERASER" : "WAITING_UNTIL", null, null));
        }
        state = "RUNNING";
        for (int i = 0; i < ordered.size(); i++) {
            if (ordered.get(i).step() != null) {
                handle(activities, i, ordered.get(i));
            }
        }
        state = "FINISHED";
        finishedAt = now();
        return status();
    }

    private void handle(ErasureActivities activities, int index, Retained r) {
        String until = r.retainUntil();
        while (true) {
            update(index, until, "WAITING_UNTIL", null, null);
            sleepUntil(PolicyEngine.endOf(LocalDate.parse(until)));

            RetentionCheck check = activities.recheckRetention(request.subjectId(), r.store(), r.purpose(),
                    request.kind(), request.purposes());
            if (check.decision() == null || check.copies() == 0) {
                update(index, until, "NOTHING_LEFT", check.detail(), null);
                return;
            }
            if (check.decision() == Decision.RETAIN) {
                // Still required (the policy changed, or the date moved): keep waiting, with the new date.
                until = check.retainUntil();
                update(index, until, "WAITING_UNTIL", "Still required: " + check.detail(), null);
                if (!PolicyEngine.endOf(LocalDate.parse(until)).isAfter(Instant.ofEpochMilli(Workflow.currentTimeMillis()))) {
                    // Our clock says it ended, the activity's clock says not yet (clock skew): don't spin.
                    Workflow.sleep(CLOCK_SKEW_PAUSE);
                }
                continue;
            }
            if (check.decision() == Decision.KEEP) {
                update(index, until, "KEPT", check.detail(), null);
                return;
            }
            if (check.decision() == Decision.HOLD) {
                waitForHolds(index, until, check.detail());
                continue;
            }
            update(index, until, "ERASING", check.detail(), null);
            StepResult result;
            try {
                result = activities.runStep(request.subjectId(), r.step(), List.of(r.purpose()));
            } catch (ActivityFailure failure) {
                // Forward only, as in the saga: try again tomorrow instead of giving up on the deletion.
                update(index, until, "BLOCKED", r.step() + " failed: " + ErasureWorkflowImpl.reason(failure), null);
                Workflow.sleep(RECHECK_EVERY);
                continue;
            }
            if (result.waitingForHold()) {
                waitForHolds(index, until, result.detail());
                continue;
            }
            update(index, until, "ERASED", result.detail(), result);
            log.info("Retention ended for {} {}: {}", r.store(), r.purpose(), result.detail());
            return;
        }
    }

    private void waitForHolds(int index, String until, String detail) {
        update(index, until, "WAITING_FOR_HOLD", detail, null);
        Workflow.await(RECHECK_EVERY, () -> holdsChanged);
        holdsChanged = false;
    }

    /** A durable timer. A date in the past means "now". */
    private static void sleepUntil(Instant when) {
        long millis = when.toEpochMilli() - Workflow.currentTimeMillis();
        if (millis > 0) {
            Workflow.sleep(Duration.ofMillis(millis));
        }
    }

    private void update(int index, String until, String itemState, String detail, StepResult result) {
        RetentionItem old = items.get(index);
        items.set(index, new RetentionItem(old.store(), old.purpose(), until, wakesAt(until), itemState,
                detail == null ? old.detail() : detail, result));
    }

    private static String wakesAt(String until) {
        return PolicyEngine.endOf(LocalDate.parse(until)).toString();
    }

    @Override
    public void holdsChanged() {
        holdsChanged = true;
    }

    @Override
    public RetentionStatus status() {
        return new RetentionStatus(workflowId, request == null ? null : request.subjectId(), state,
                List.copyOf(items), startedAt, finishedAt);
    }

    private static String now() {
        return Instant.ofEpochMilli(Workflow.currentTimeMillis()).toString();
    }
}
