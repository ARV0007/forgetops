package com.forgetops.saga;

import com.forgetops.adversary.AdversaryModel.AttackSummary;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.notary.NotaryModel.NotarySummary;
import com.forgetops.score.ScoreModel.ScoreRequest;
import com.forgetops.score.ScoreModel.ScoreSummary;
import io.temporal.activity.ActivityInterface;

import java.util.List;
import java.util.UUID;

/**
 * The parts of the saga that touch the real world (databases, Qdrant, the key vault).
 * Workflow code must be deterministic, so anything that does I/O lives here instead.
 *
 * Temporal runs every activity AT LEAST once, and sometimes twice (a crash after the work
 * but before Temporal hears "done"). So every activity must be idempotent:
 * running it again must be harmless.
 */
@ActivityInterface
public interface ErasureActivities {

    /** Dry run: count LIVE copies, ask Counsel, and decide which steps will run (now or after a hold). Read-only. */
    ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes);

    /**
     * Run one erase step (e.g. PURGE_VECTORS, SHRED_KEY), only for these purposes (null = all). Idempotent.
     * If a legal hold froze the step after approval, nothing is touched and waitingForHold is true.
     */
    StepResult runStep(UUID subjectId, String step, List<String> purposes);

    /** Recount: what is still LIVE that should be gone, what is kept on purpose, is the key gone? Read-only. */
    VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired);

    /**
     * Day 12: the Adversary attacks the company's AI with the kit taken before the erasure. Read-only for
     * everything it attacks; stores its report (no personal data) and returns counts only. Idempotent:
     * the same round twice returns the same report.
     */
    AttackSummary attack(UUID subjectId, String workflowId, int round);

    /**
     * Day 13: when the erasure ends, score what was measured and store the certificate body. No personal data.
     * Idempotent: the same erasure run always gets the same certificate.
     */
    ScoreSummary score(ScoreRequest request);

    /** Day 14: sign the certificate and append it to the transparency log. Idempotent: signed and logged once. */
    NotarySummary notarize(UUID certificateId);

    /** Day 10, for the retention timer: is this group still required by law, held, or due now? Read-only. */
    RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                    List<String> purposes);
}
