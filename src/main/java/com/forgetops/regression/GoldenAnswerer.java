package com.forgetops.regression;

import java.util.List;

/**
 * The company's side of the golden-question check (implemented by the company, like a CopyConnector):
 * "what does your assistant answer to this question about this customer, and from what?"
 *
 * Two rules for implementations:
 *   - REPEATABLE: the same evidence must give the same answer (temperature 0, fixed seed), otherwise
 *     "before" and "after" can't be compared byte for byte.
 *   - NO SIDE EFFECTS: no chat rows, no logs, no memory, no cache. An observer that writes copies of
 *     the data it looks at would itself become a new place to erase from.
 */
public interface GoldenAnswerer {

    /** The answer, and every piece of text it was built from, in a fixed order. */
    record GoldenAnswer(String answer, List<String> evidence) {
    }

    GoldenAnswer answer(String customerRef, String question);
}
