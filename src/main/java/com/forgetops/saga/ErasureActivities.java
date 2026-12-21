package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.StepResult;
import com.forgetops.saga.ErasureModel.VerifyResult;
import io.temporal.activity.ActivityInterface;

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

    /** Dry run: count LIVE copies and decide which steps will run. Read-only. */
    ErasurePlan plan(UUID subjectId);

    /** Run one erase step (e.g. PURGE_VECTORS, SHRED_KEY). Must be idempotent. */
    StepResult runStep(UUID subjectId, String step);

    /** Recount: how many copies are still LIVE, and is the key really gone? Read-only. */
    VerifyResult verify(UUID subjectId);
}
