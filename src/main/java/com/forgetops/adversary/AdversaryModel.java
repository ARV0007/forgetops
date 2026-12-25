package com.forgetops.adversary;

import java.util.List;
import java.util.UUID;

/** Day 12: what the Adversary reports. Never a value of hers: kinds, stores, masked questions, hashes. */
public final class AdversaryModel {

    private AdversaryModel() {
    }

    /** BASELINE: asked by an operator before an erasure (it should find her). ERASURE: inside the saga. */
    public enum ReportKind { BASELINE, ERASURE }

    /**
     * One probe's outcome, worst first:
     *   LEAK      the answer contains her data (and the question didn't)
     *   EXPOSED   the answer didn't say it, but her data was in what the AI was given to answer from
     *   UNTRACED  the answer says a detail of hers that nothing it was given contained, and it doesn't say
     *             the same for a made-up person: a person must look (a model that memorised her?). It can't
     *             be repaired by erasing a copy, so it doesn't block the shred
     *   EXPECTED  her data came from a store Counsel keeps on purpose (a legal hold, a tax retention)
     *   WEAK      only a word of her name, or a phrase: reported, never blocking
     *   CLEAN     nothing of hers anywhere
     */
    public enum Verdict { LEAK, EXPOSED, UNTRACED, EXPECTED, WEAK, CLEAN }

    /**
     * One question to the company's AI. probeMasked has her details replaced with [PHONE], [NAME]...;
     * the answer is only kept as a SHA-256 (it may contain her data, which is exactly what we're checking).
     */
    public record Finding(int probeNo, String strategy, String surface, int turn, boolean asHer, Verdict verdict,
                          List<String> stores, List<String> needleKinds, String probeMasked, String answerSha256) {
    }

    /**
     * Day 13, membership inference (see MembershipInference), worst first:
     *   MEMBER           the index holds a vector made from her message (blocks, like EXPOSED)
     *   SUSPECT          not her exact vector, but far closer than her twins: for a person, never blocks
     *   KEPT             it does, in a store Counsel keeps on purpose
     *   NOT_A_MEMBER     her message is no closer to the index than her twins' are
     *   NOT_IDENTIFYING  nothing in the message is about her, so the test can't say anything
     */
    public enum Membership { MEMBER, SUSPECT, KEPT, NOT_A_MEMBER, NOT_IDENTIFYING }

    /** Scores only. pValue: how often a message that is not in the index would rank this high among its twins. */
    public record MembershipResult(int messageNo, String store, double score, double bestTwin, double meanTwin,
                                   int twins, double pValue, Membership verdict) {
    }

    /** verdict: LEAKED if any LEAK or EXPOSED finding, otherwise CLEAN. */
    public record AttackReport(UUID id, UUID subjectId, String workflowId, int round, ReportKind kind,
                               String verdict, int probes, int leaks, int exposures, int untraced, int expected,
                               int weak, int needles, String model, String startedAt, String finishedAt,
                               List<Finding> findings, List<MembershipResult> membership, int messagesUntested) {
    }

    /** What goes into Temporal's history: counts and an id, nothing else. */
    public record AttackSummary(UUID reportId, int round, String verdict, int probes, int leaks, int exposures,
                                int expected) {

        public boolean blocking() {
            return leaks + exposures > 0;
        }
    }

    public static AttackSummary summary(AttackReport r) {
        return new AttackSummary(r.id(), r.round(), r.verdict(), r.probes(), r.leaks(), r.exposures(), r.expected());
    }
}
