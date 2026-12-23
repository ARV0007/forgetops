package com.forgetops.tracer;

import java.util.List;
import java.util.Set;

public final class TracerModel {

    private TracerModel() {
    }

    /**
     * What the Tracer knows about the person, built while her data still exists:
     *   facts      shown to the judge ("name: Priya Sharma", her messages, what the agent remembers)
     *   sentences  compared by meaning with every sentence in the stores
     *   anchors    her distinguishing details (Indore, Sharma, 7731...). A judge's YES must point at one.
     *   ownWords   sentences that are exact copies of her own words: exact matching already handles
     *              those, so they don't use up judge calls
     */
    public record Profile(List<String> facts, List<String> sentences, Set<String> anchors, Set<String> ownWords) {
    }

    /**
     * What the judge said, after the guardrails had their say. rejected = why a guardrail stepped in.
     * followUp = this was the second look at a copy made from a copy where she was already confirmed.
     */
    public record Verdict(boolean refersToHer, List<String> spans, String reason, String rejected,
                          boolean followUp) {

        public boolean confirmed() {
            return refersToHer && rejected == null && !spans.isEmpty();
        }
    }

    public enum Action {
        CUT_OUT,          // a shared copy in a store that redacts: cut the phrases out, keep the rest
        ADOPT,            // a copy in a store that deletes/rebuilds/purges: give her a passport, its step handles it
        ALREADY_TRACKED,  // like ADOPT, but she already has a LIVE passport there
        NEEDS_HUMAN,      // the judge says yes but gave no usable phrase, or it would cut too much
        NONE              // judged, and it is NOT her
    }

    /** One text the Tracer looked at. spans are personal data: shown to the operator, never sent to Temporal. */
    public record Finding(String store, String locator, double similarity, String verdict, List<String> spans,
                          String reason, Action action) {
    }

    /** judged = first looks (meaning search), followUps = second looks (copies made from a confirmed copy). */
    public record TraceResult(int judged, int followUps, List<Finding> findings) {
    }

    /** evidenceKept = confirmed phrases newly stored (encrypted under her key) for the later steps. */
    public record ApplyResult(int judged, int followUps, int cutOut, int adopted, int needsHuman, int evidenceKept) {
    }
}
