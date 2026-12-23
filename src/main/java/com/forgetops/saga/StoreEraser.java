package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One erase step that clears one or more stores. Every Spring bean implementing this is
 * picked up automatically: the planner puts it in the plan, the activities run it.
 *
 * THE rule: erase() must be idempotent. Temporal may run it twice (the app can crash after
 * the work is done but before Temporal hears about it). The second run must notice the work
 * is already done and report alreadyDone = true instead of doing harm.
 */
public interface StoreEraser {

    /** Step name shown in the plan and in Temporal, e.g. "PURGE_VECTORS". */
    String step();

    /** The stores this step clears. */
    List<String> stores();

    /** Lower runs first. */
    int order();

    /** One line for the dry-run plan: what this step will do. */
    String what();

    /** Does this step have anything to do? By default: only if its stores hold LIVE copies. */
    default boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return stores().stream().anyMatch(s -> liveByStore.getOrDefault(s, 0) > 0);
    }

    /** Do the erasure. Must be safe to run more than once. */
    EraseOutcome erase(UUID subjectId);

    /**
     * Day 10: do the erasure within a scope (only some purposes, and never inside a frozen store).
     * Steps that can't narrow themselves keep the Day 5 behaviour; the planner only gives them a scope
     * of "everything", or doesn't run them.
     */
    default EraseOutcome erase(UUID subjectId, StepScope scope) {
        return erase(subjectId);
    }

    /** Day 10: can this step erase only the copies with certain purposes in its stores? */
    default boolean scopedByPurpose() {
        return false;
    }

    /**
     * Day 10: steps that only make sense for "forget me" (finding untracked copies, rephrasings,
     * shredding the one key that covers everything). A purpose withdrawal never runs them.
     */
    default boolean fullErasureOnly() {
        return false;
    }

    /** Day 10: the stores whose Counsel decisions say whether this step runs (default: its own stores). */
    default List<String> decidedBy() {
        return stores();
    }

    /**
     * Day 10: the stores whose legal holds freeze this step (default: its own stores). A step that only
     * STOPS USING her data, without changing or deleting any of it, may run under a hold: empty list.
     */
    default List<String> frozenBy() {
        return stores();
    }

    /** Day 10: must this step wait while ANY legal hold on her is active (not just one on its own stores)? */
    default boolean waitsForEveryHold() {
        return false;
    }
}
