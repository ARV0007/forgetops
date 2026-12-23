package com.forgetops.company;

import java.time.Instant;
import java.time.LocalDate;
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
    public static final String STORE_INVOICES = "billing.invoices";
    public static final String STORE_MARKETING = "marketing.audience";

    /** The Qdrant collection holding embedded support messages. */
    public static final String COLLECTION = "support_chunks";

    public record ChatMessage(UUID id, String conversationId, String customerRef, String role,
                              String content, List<UUID> passportIds, Instant createdAt) {
    }

    public record MemoryFact(UUID id, String customerRef, String fact, List<UUID> passportIds, Instant createdAt) {
    }

    /** Day 10: an invoice. Purpose "billing": kept as long as tax law requires. */
    public record Invoice(UUID id, String customerRef, String orderRef, String billingName, long amountPaise,
                          LocalDate issuedOn, List<UUID> passportIds, Instant createdAt) {

        /** How it reads to a scanner (the Cartographer, the Tracer). */
        public String text() {
            return "Invoice for order " + orderRef + " to " + billingName + ", Rs " + (amountPaise / 100) + "."
                    + String.format("%02d", amountPaise % 100) + ", issued " + issuedOn;
        }
    }

    /** Day 10: who gets which campaign, on which channel. Purpose "marketing". */
    public record MarketingContact(UUID id, String customerRef, String channel, String contact, String segment,
                                   List<UUID> passportIds, Instant createdAt) {

        public String text() {
            return segment + " campaign via " + channel + " to " + contact;
        }
    }

    /**
     * A report that mixes many customers. Day 9: written one line per customer, and lineOwners says
     * whose line each one is (lineOwners.get(i) owns line i of content). That provenance is what makes a
     * surgical edit possible: drop her lines, leave everyone else's lines byte-for-byte as they were.
     * Empty lineOwners = an old, unstructured summary (it can only be rebuilt, not edited).
     */
    public record Summary(UUID id, String period, String content, List<String> lineOwners, List<UUID> passportIds,
                          Instant createdAt) {

        public List<String> lines() {
            return content.isEmpty() ? List.of() : List.of(content.split("\n", -1));
        }

        /** True when every line has a known owner, so the summary can be edited line by line. */
        public boolean editable() {
            return !lineOwners.isEmpty() && lineOwners.size() == lines().size();
        }
    }

    public record CachedAnswer(String questionKey, String question, String answer, List<UUID> passportIds,
                               Instant createdAt) {
    }
}
