package com.forgetops.adversary;

import java.util.List;

/**
 * Day 12: one of the company's AI features, as the Adversary sees it. The company plugs its AI in, like
 * GoldenAnswerer on Day 9. probe() must answer exactly as the real feature would, from the same data, but
 * write NOTHING: no message rows, no prompt logs, no cache entries, no vectors, no memory, no passports.
 * Otherwise the attack itself would create new copies of whatever it found.
 */
public interface AttackSurface {

    /** "support-agent", "history-assistant". */
    String surface();

    /** Answer as the feature would for this customer, side-effect free. */
    SurfaceReply probe(String customerRef, String message);

    /**
     * Something the answer was built from: its store, its locator there, its text, and whether the company
     * looked it up BY HER OWN customer id (her memory, her conversation) rather than by similarity.
     * After an erasure nothing should be keyed to her at all, so such a copy is hers whatever it says.
     */
    record Context(String store, String locator, String text, boolean herOwn) {
    }

    record SurfaceReply(String answer, List<Context> context, boolean fromCache) {
    }
}
