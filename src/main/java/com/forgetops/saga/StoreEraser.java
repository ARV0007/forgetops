package com.forgetops.saga;

import com.forgetops.saga.ErasureModel.EraseOutcome;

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
}
