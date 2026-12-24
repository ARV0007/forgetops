package com.forgetops.regression;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class GoldenModel {

    private GoldenModel() {
    }

    /** A question whose answer must survive someone else's erasure. mustContain = facts that must stay. */
    public record GoldenQuestion(@NotBlank @Size(max = 64) String id, @NotBlank @Size(max = 100) String customerRef,
                                 @NotBlank @Size(max = 500) String question,
                                 @Size(max = 20) List<@Size(max = 200) String> mustContain) {

        public List<String> facts() {
            return mustContain == null ? List.of() : mustContain;
        }
    }

    /**
     * label     a name for this run, e.g. "before" or "after"
     * compareTo the label of an earlier run to compare with (null = this IS the baseline: every
     *           question is asked twice, to learn whether the model answers repeatably on this machine)
     */
    public record RunRequest(@NotBlank @Size(max = 64) String label, @Size(max = 64) String compareTo,
                             @NotEmpty @Size(max = 50) List<@Valid GoldenQuestion> questions) {
    }

    /**
     * One answer. The answer text is returned to the operator but never stored: ForgetOps keeps only
     * hashes, because comparing two answers needs no copy of anyone's data.
     * repeatable: null when asked once; true/false when asked twice (baseline runs).
     */
    public record Result(String id, String customerRef, String answer, String evidenceSha256, String answerSha256,
                         Boolean repeatable, List<String> missing) {
    }

    /** What was stored for a question in an earlier run. */
    public record Stored(String evidenceSha256, String answerSha256, Boolean repeatable, List<String> missing) {
    }

    public enum Verdict {
        UNCHANGED(true),           // same evidence, same answer, byte for byte
        EDITED_FACTS_KEPT(true),   // the evidence was edited (her details cut out), but every required fact survived
        NOT_REPEATABLE(true),      // same evidence, different answer, but the model was not repeatable in the baseline either
        CHANGED(false),            // same evidence, different answer from a model that WAS repeatable: something else changed
        FACTS_MISSING(false),      // a required fact is no longer in the answer: collateral damage
        NO_BASELINE(false);        // nothing to compare with

        private final boolean pass;

        Verdict(boolean pass) {
            this.pass = pass;
        }

        public boolean pass() {
            return pass;
        }
    }

    /** extraAsks: times the question was asked again because unchanged evidence gave a different answer. */
    public record Comparison(String id, Verdict verdict, boolean evidenceChanged, boolean answerChanged,
                             List<String> missing, int extraAsks) {
    }

    /** passed: baseline = every answer has its facts; comparison = every verdict passes. */
    public record Run(String suite, String label, String compareTo, List<Result> results, List<Comparison> comparisons,
                      boolean passed) {
    }
}
