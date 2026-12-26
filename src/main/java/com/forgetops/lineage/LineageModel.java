package com.forgetops.lineage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The lineage vocabulary: stores, passports and their states. */
public final class LineageModel {

    private LineageModel() {
    }

    /** How data is forgotten in a store. */
    public enum ErasureMethod {
        CRYPTO_SHRED,   // destroy the person's key; bytes stay but are unreadable
        DELETE,         // remove the row / key / file
        PURGE_VECTOR,   // delete the point AND force the index to physically drop it (ghost vectors, Day 4)
        REDACT,         // cut the person out of text that also belongs to others
        REGENERATE,     // rebuild an LLM output from what is left
        RETRAIN         // train the affected part of a model again without the person (Day 16)
    }

    public enum PassportKind {
        ORIGINAL,       // data the person gave us directly
        DERIVED,        // made from other copies (chunk, summary, cache entry...)
        DISCOVERED      // nobody registered it; the Cartographer found it later (Day 7)
    }

    public enum PassportStatus {
        LIVE,
        NEUTRALIZED,
        ERASED
    }

    public record DataStore(String name, String kind, ErasureMethod erasureMethod, String description) {
    }

    /** One copy of one person's data, in one store. */
    public record Passport(
            UUID id,
            UUID subjectId,
            String store,
            String locator,
            String purpose,
            PassportKind kind,
            PassportStatus status,
            List<UUID> derivedFrom,
            Instant createdAt,
            Instant statusChangedAt) {

        public boolean isLive() {
            return status == PassportStatus.LIVE;
        }
    }
}
