package com.forgetops.surgeon;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The read-only half of a connector: lets the Cartographer (Day 7) look at EVERY copy in a store,
 * not just the ones with passports, to find copies nobody registered.
 */
public interface CopyScanner {

    /** The store name, matching the registry (e.g. "chat.transcripts"). */
    String store();

    /** Every copy in the store: locator -> the text inside it. */
    Map<String, String> scanAll();

    /**
     * Where this store physically lives, e.g. "table:company_chat_message" or "file:/abs/path/x.jsonl".
     * When the Cartographer looks for UNKNOWN places, it skips these: they are already covered.
     */
    default List<String> locations() {
        return List.of();
    }

    /**
     * True when every copy here is text a machine wrote (memory notes, summary lines), so nobody's own
     * words live here. The Tracer may then cut a confirmed phrase even if it is the whole copy.
     * False (the safe default) for chat messages, vector chunks of messages, prompt logs, caches.
     */
    default boolean machineWritten() {
        return false;
    }

    /**
     * Whose copy each of these is (the customer whose conversation it belongs to), when the store knows.
     * A copy in HER conversation is hers even if other people's data was mixed into it: the surgeon
     * deletes it, so the Tracer doesn't need to judge it. Default: unknown (empty map).
     */
    default Map<String, String> owners(Collection<String> locators) {
        return Map.of();
    }
}
