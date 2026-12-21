package com.forgetops.saga;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Everything the erasure saga passes around.
 *
 * Temporal stores every input and output of a workflow in its history (that is how it can
 * replay after a crash). So these records hold ids, store names and counts, and NEVER the
 * person's actual data: otherwise the erasure itself would create a new copy to erase.
 */
public final class ErasureModel {

    private ErasureModel() {
    }

    public enum ErasureState {
        PLANNING,             // working out what would be erased (dry run)
        AWAITING_APPROVAL,    // plan is ready; a human must approve or reject it
        ERASING,              // running the steps, one after another
        BLOCKED,              // a step kept failing; waiting for a human to say "retry"
        VERIFYING,            // re-counting what is still LIVE
        COMPLETED,            // nothing LIVE left and the key is gone
        COMPLETED_WITH_GAPS,  // every step ran, but some stores have no eraser yet
        REJECTED,             // a human said no: nothing was touched
        EXPIRED               // nobody decided in time: nothing was touched
    }

    /** The workflow's input. Timeouts travel inside it, so they are recorded in history too. */
    public record ErasureRequest(UUID subjectId, String requestedBy, String reason,
                                 long approvalTimeoutSeconds, long stepTimeoutSeconds,
                                 long heartbeatTimeoutSeconds, int maxAttempts) {
    }

    /** One step of the plan, e.g. PURGE_VECTORS over qdrant.support_chunks + backups.qdrant. */
    public record PlannedStep(int order, String step, List<String> stores, int liveCopies, String what) {
    }

    /** A store that holds LIVE copies but has no eraser yet. Reported, never silently skipped. */
    public record Gap(String store, String method, int liveCopies, String why) {
    }

    /** The dry run: what WOULD happen. Nothing has been touched when this is produced. */
    public record ErasurePlan(UUID subjectId, int totalLiveCopies, List<PlannedStep> steps, List<Gap> gaps) {
    }

    /** What one eraser reports back. alreadyDone = an earlier attempt had already finished the job. */
    public record EraseOutcome(int copiesErased, boolean alreadyDone, String detail) {
    }

    /** One finished step, as the workflow records it. attempt > 1 means Temporal had to retry it. */
    public record StepResult(String step, int attempt, int copiesErased, boolean alreadyDone, String detail,
                             String startedAt, String finishedAt) {
    }

    /** The recount after all steps. */
    public record VerifyResult(int liveCopies, Map<String, Integer> liveByStore, boolean keyDestroyed) {
    }

    /** What anyone can ask the workflow at any moment (a Temporal query). */
    public record ErasureStatus(String workflowId, UUID subjectId, ErasureState state,
                                String requestedBy, String reason, ErasurePlan plan,
                                String decidedBy, String rejectionReason,
                                String currentStep, String blockedReason,
                                List<StepResult> steps, VerifyResult verification,
                                String startedAt, String finishedAt) {
    }
}
