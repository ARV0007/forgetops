package com.forgetops.company;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Rows of the demo company's own tables, and the store names they map to in ForgetOps. */
public final class CompanyModel {

    private CompanyModel() {
    }

    // Store names, matching the data_store registry (V2__lineage.sql).
    public static final String STORE_CHAT = "chat.transcripts";
    public static final String STORE_CHUNKS = "qdrant.support_chunks";
    public static final String STORE_MEMORY = "agent.memory";
    public static final String STORE_SUMMARIES = "agent.summaries";
    public static final String STORE_CACHE = "cache.answers";
    public static final String STORE_TRACES = "logs.llm_traces";

    /** The Qdrant collection holding embedded support messages. */
    public static final String COLLECTION = "support_chunks";

    public record ChatMessage(UUID id, String conversationId, String customerRef, String role,
                              String content, List<UUID> passportIds, Instant createdAt) {
    }

    public record MemoryFact(UUID id, String customerRef, String fact, List<UUID> passportIds, Instant createdAt) {
    }

    public record Summary(UUID id, String period, String content, List<UUID> passportIds, Instant createdAt) {
    }

    public record CachedAnswer(String questionKey, String question, String answer, List<UUID> passportIds,
                               Instant createdAt) {
    }
}
