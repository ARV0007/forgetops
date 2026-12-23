package com.forgetops.surgeon;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Where the Tracer keeps the phrases its judge confirmed ("the lady in Indore who got the wrong size
 * of the blue kurta"), so every LATER erase step can cut them too: the vector repair, the memory,
 * the summaries. Temporal can't carry them between steps (no personal data in workflow history),
 * so they wait here, encrypted under her own key. When SHRED_KEY destroys the key, these notes
 * become unreadable together with everything else of hers.
 */
public interface EvidenceStore {

    /** Phrases confirmed as hers. Empty once her key is gone. */
    List<String> phrases(UUID subjectId);

    /** Keep these phrases; ones already kept are skipped. Returns how many were new. */
    int keep(UUID subjectId, Collection<String> phrases, String foundIn);

    /** For tests and tools that run without a Tracer. */
    EvidenceStore NONE = new EvidenceStore() {
        @Override
        public List<String> phrases(UUID subjectId) {
            return List.of();
        }

        @Override
        public int keep(UUID subjectId, Collection<String> phrases, String foundIn) {
            return 0;
        }
    };
}
