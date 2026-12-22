package com.forgetops.surgeon;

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
}
