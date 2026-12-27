package com.forgetops.saga;

import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.score.ScoreModel.ScoreSummary;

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
        WAITING_FOR_HOLDS,    // Day 10: everything allowed is done; held stores wait for the hold's release
        COMPLETED,            // nothing LIVE left that should be gone, and the key is gone (if it had to go)
        COMPLETED_WITH_RETENTION, // Day 10: done, except copies the law says to keep; a timer erases them later
        COMPLETED_WITH_GAPS,  // every step ran, but some stores have no eraser yet
        REJECTED,             // a human said no: nothing was touched
        EXPIRED               // nobody decided in time: nothing was touched
    }

    /**
     * The workflow's input. Timeouts travel inside it, so they are recorded in history too.
     * Day 10: kind and purposes say WHAT she asked for ("forget me" or "stop using it for marketing").
     */
    public record ErasureRequest(UUID subjectId, String requestedBy, String reason,
                                 RequestKind kind, List<String> purposes,
                                 long approvalTimeoutSeconds, long stepTimeoutSeconds,
                                 long heartbeatTimeoutSeconds, int maxAttempts) {

        /** The Day 5 shape: a full erasure. */
        public ErasureRequest(UUID subjectId, String requestedBy, String reason, long approvalTimeoutSeconds,
                              long stepTimeoutSeconds, long heartbeatTimeoutSeconds, int maxAttempts) {
            this(subjectId, requestedBy, reason, RequestKind.ERASE_ALL, List.of(), approvalTimeoutSeconds,
                    stepTimeoutSeconds, heartbeatTimeoutSeconds, maxAttempts);
        }

        /** Workflows started before Day 10 have no kind in their history: they were full erasures. */
        public RequestKind kindOrDefault() {
            return kind == null ? RequestKind.ERASE_ALL : kind;
        }

        public List<String> purposesOrEmpty() {
            return purposes == null ? List.of() : purposes;
        }
    }

    /**
     * One step of the plan, e.g. PURGE_VECTORS over qdrant.support_chunks + backups.qdrant.
     * Day 10: purposes = only her copies with these purposes in those stores (null = all of her copies there).
     */
    public record PlannedStep(int order, String step, List<String> stores, int liveCopies, String what,
                              List<String> purposes) {

        public PlannedStep(int order, String step, List<String> stores, int liveCopies, String what) {
            this(order, step, stores, liveCopies, what, null);
        }
    }

    /**
     * Day 10: copies the law says to keep until a date (e.g. invoices). After the main erasure, a
     * RetentionWorkflow per store sleeps until the day after retainUntil, re-checks, then runs step.
     */
    public record Retained(String store, String purpose, int copies, String ruleId, String retainUntil, String step) {
    }

    /** Day 10: a store under a legal hold. Its steps run when the hold is released. */
    public record Held(String store, int copies, String caseRef) {
    }

    /** A store that holds LIVE copies but has no eraser yet. Reported, never silently skipped. */
    public record Gap(String store, String method, int liveCopies, String why) {
    }

    /**
     * The dry run: what WOULD happen. Nothing has been touched when this is produced.
     * Day 10: Counsel's decisions, the steps that must wait for a hold (deferred), the copies kept by law
     * (retained) or because she didn't ask (kept), and the exact policy that decided it all.
     */
    public record ErasurePlan(UUID subjectId, int totalLiveCopies, List<PlannedStep> steps, List<Gap> gaps,
                              RequestKind kind, List<String> purposes, List<GroupDecision> decisions,
                              List<PlannedStep> deferredSteps, List<Held> held, List<Retained> retained,
                              int keptCopies, String policyVersion, String policySha256) {

        public ErasurePlan(UUID subjectId, int totalLiveCopies, List<PlannedStep> steps, List<Gap> gaps) {
            this(subjectId, totalLiveCopies, steps, gaps, RequestKind.ERASE_ALL, List.of(), List.of(), List.of(),
                    List.of(), List.of(), 0, null, null);
        }
    }

    /** Day 10: what a step may touch this time. purposes null = all of her copies in its stores. */
    public record StepScope(List<String> purposes, List<String> frozenStores) {

        public static StepScope everything() {
            return new StepScope(null, List.of());
        }

        public boolean allPurposes() {
            return purposes == null;
        }

        public boolean frozen(String store) {
            return frozenStores != null && frozenStores.contains(store);
        }
    }

    /** What one eraser reports back. alreadyDone = an earlier attempt had already finished the job. */
    public record EraseOutcome(int copiesErased, boolean alreadyDone, String detail) {
    }

    /**
     * One finished step, as the workflow records it. attempt > 1 means Temporal had to retry it.
     * Day 10: waitingForHold = a legal hold froze one of its stores just before it ran; nothing was touched.
     */
    public record StepResult(String step, int attempt, int copiesErased, boolean alreadyDone, String detail,
                             String startedAt, String finishedAt, boolean waitingForHold) {

        public StepResult(String step, int attempt, int copiesErased, boolean alreadyDone, String detail,
                          String startedAt, String finishedAt) {
            this(step, attempt, copiesErased, alreadyDone, detail, startedAt, finishedAt, false);
        }
    }

    /**
     * The recount after all steps. liveCopies = copies still LIVE that should be gone.
     * Day 10: keptCopies = copies LIVE on purpose (kept by law, or not part of her request);
     * keyRequired = the plan included shredding her key.
     */
    public record VerifyResult(int liveCopies, Map<String, Integer> liveByStore, boolean keyDestroyed,
                               int keptCopies, Map<String, Integer> keptByStore, boolean keyRequired) {

        public VerifyResult(int liveCopies, Map<String, Integer> liveByStore, boolean keyDestroyed) {
            this(liveCopies, liveByStore, keyDestroyed, 0, Map.of(), true);
        }

        /** Nothing left that should be gone. */
        public boolean clean() {
            return liveCopies == 0 && (keyDestroyed || !keyRequired);
        }
    }

    /** Day 10: what the retention timer finds when it wakes up. */
    public record RetentionCheck(Decision decision, String retainUntil, int copies, String detail) {
    }

    /**
     * Day 10: the retention timer's input. One child workflow per person ("retention-{subjectId}"),
     * started by the erasure and left running after it (it may sleep for years).
     */
    public record RetentionRequest(UUID subjectId, RequestKind kind, List<String> purposes, List<Retained> items,
                                   String parentWorkflowId, long stepTimeoutSeconds, long heartbeatTimeoutSeconds,
                                   int maxAttempts) {
    }

    /** One retained group as the timer sees it. state: WAITING_UNTIL, WAITING_FOR_HOLD, ERASED, NOTHING_LEFT, KEPT, NO_ERASER. */
    public record RetentionItem(String store, String purpose, String retainUntil, String wakesAt, String state,
                                String detail, StepResult result) {
    }

    /** Day 10: what anyone can ask the retention timer. */
    public record RetentionStatus(String workflowId, UUID subjectId, String state, List<RetentionItem> items,
                                  String startedAt, String finishedAt) {
    }

    /**
     * What anyone can ask the workflow at any moment (a Temporal query). Day 12: attacks are the Adversary's
     * rounds (counts only); repairNeeded means it found her data, and the retry that repairs it needs four eyes.
     */
    public record ErasureStatus(String workflowId, UUID subjectId, ErasureState state,
                                String requestedBy, String reason, ErasurePlan plan,
                                String decidedBy, String rejectionReason,
                                String currentStep, String blockedReason,
                                List<StepResult> steps, VerifyResult verification,
                                String startedAt, String finishedAt,
                                List<String> waitingFor, List<String> retentionWorkflows,
                                List<AttackSummary> attacks, boolean repairNeeded,
                                ScoreSummary forgetScore, NotarySummary notarized,
                                String stateSince, String traceparent) {

        public ErasureStatus(String workflowId, UUID subjectId, ErasureState state, String requestedBy, String reason,
                             ErasurePlan plan, String decidedBy, String rejectionReason, String currentStep,
                             String blockedReason, List<StepResult> steps, VerifyResult verification,
                             String startedAt, String finishedAt) {
            this(workflowId, subjectId, state, requestedBy, reason, plan, decidedBy, rejectionReason, currentStep,
                    blockedReason, steps, verification, startedAt, finishedAt, List.of(), List.of(), List.of(), false, null, null, null, null);
        }
    }
}
