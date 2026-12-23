package com.forgetops.counsel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Counsel's vocabulary. Like the saga's records, these travel through Temporal history and the
 * REST API, so they hold store names, purposes, rule ids and dates, never the person's data.
 */
public final class CounselModel {

    private CounselModel() {
    }

    /** What the person asked for. */
    public enum RequestKind {
        ERASE_ALL,           // "forget me"
        WITHDRAW_PURPOSES    // "stop using my data for X" (e.g. marketing), keep the rest
    }

    /** What happens to one group of copies (one store, one purpose). */
    public enum Decision {
        ERASE,   // erase it now
        RETAIN,  // a law says keep it, until a date; erased automatically afterwards
        KEEP,    // not part of this request (a purpose she did not withdraw)
        HOLD     // a legal hold freezes it until a human releases the hold
    }

    /** How a retention period is counted. */
    public enum RetentionClock {
        FROM_COPY,                 // from the day the copy was made
        INDIAN_FY_ANNUAL_RETURN    // from 31 Dec after the end of the Indian financial year (Apr-Mar) the copy falls in
    }

    /** One rule of the policy file. purpose/store "*" match anything. */
    public record Rule(String id, String purpose, String store, List<RequestKind> on, Decision decide,
                       Integer retainMonths, RetentionClock clock, String basis) {
    }

    /** The whole policy, plus the SHA-256 of the file it came from (recorded in every plan). */
    public record Policy(String version, String sha256, Map<String, String> purposes, List<Rule> rules) {
    }

    /** A legal hold. stores empty = every store. Active while releasedAt is null. */
    public record LegalHold(UUID id, UUID subjectId, List<String> stores, String caseRef, String reason,
                            String placedBy, Instant placedAt, String releasedBy, Instant releasedAt) {

        public boolean active() {
            return releasedAt == null;
        }

        public boolean covers(String store) {
            return active() && (stores.isEmpty() || stores.contains(store));
        }
    }

    /** Her LIVE copies in one store with one purpose. oldestCopy starts retention clocks. */
    public record CopyGroup(String store, String purpose, int copies, Instant oldestCopy) {
    }

    /**
     * Counsel's decision for one group, with the rule that made it and why.
     * retainUntil: ISO date, only for RETAIN (or a HOLD that becomes RETAIN). holdCase: only for HOLD.
     * whenReleased: only for HOLD, what the policy decides once the hold is released.
     */
    public record GroupDecision(String store, String purpose, int copies, Decision decision, String ruleId,
                                String basis, String retainUntil, String holdCase, Decision whenReleased) {

        /** The decision that counts for planning: a hold postpones, it doesn't change the outcome. */
        public Decision outcome() {
            return decision == Decision.HOLD ? whenReleased : decision;
        }
    }

    /** Counsel's opinion on a request: one decision per group, under one version of the policy. */
    public record Opinion(UUID subjectId, RequestKind kind, List<String> purposes, String policyVersion,
                          String policySha256, List<GroupDecision> decisions) {
    }

    /**
     * What the LLM understood from the person's own words, after the guardrails.
     * status OK = safe to start; NEEDS_HUMAN = a person must decide (problems says why).
     * quote = the exact words of the request the interpretation rests on.
     */
    public record Interpretation(String status, RequestKind kind, List<String> withdraw, List<String> keep,
                                 String quote, String reason, List<String> problems) {

        public boolean ok() {
            return "OK".equals(status);
        }
    }
}
