package com.forgetops.surgeon;

import java.util.Collection;
import java.util.Map;

/**
 * How ForgetOps reaches into a store it doesn't own. The company implements one connector
 * per store (its chat table, its log files...), and ForgetOps only ever talks to stores
 * through this interface: it never runs SQL against the company's tables itself.
 *
 * Copies are addressed by the same locators their passports use (e.g. "msg:{uuid}").
 * Every method must be idempotent: a copy that is already gone is simply skipped.
 */
public interface CopyConnector extends CopyScanner {

    /** The text inside these copies, by locator. Missing copies are left out. */
    Map<String, String> read(Collection<String> locators);

    /** Remove these copies completely. Returns how many were removed by THIS call. */
    int delete(Collection<String> locators);

    /** Cut these exact strings out of these copies, keeping everything else. Returns copies changed. */
    int redact(Collection<String> locators, Collection<String> needles);

    /**
     * Day 9: remove this person's OWN parts of mixed copies (her line in a summary) and cut her details
     * out of everyone else's parts, which otherwise stay exactly as they were. Stores whose copies have
     * no per-part owners simply redact. Returns copies changed.
     */
    default int excise(Collection<String> locators, String subjectRef, Collection<String> needles) {
        return redact(locators, needles);
    }

    /**
     * Day 10: may text inside this store's copies be edited at all? An invoice may not: changing a tax
     * record falsifies it. Copies in such a store are kept whole or deleted whole, never redacted.
     */
    default boolean editable() {
        return true;
    }

    /**
     * Day 10: STOP USING these copies without changing or deleting them (restriction of processing).
     * Allowed under a legal hold. Returns how many were newly restricted by this call.
     */
    default int restrict(Collection<String> locators) {
        throw new UnsupportedOperationException(store() + " cannot restrict copies");
    }

    /** Rebuild these derived copies from what is left (e.g. a summary). Returns copies rebuilt. */
    default int regenerate(Collection<String> locators) {
        throw new UnsupportedOperationException(store() + " cannot regenerate copies");
    }

    /**
     * Day 19: how many OTHER customers typed this phrase themselves, as part of a message or as a whole message.
     * Only a store that holds people's own words knows; the others say nobody.
     */
    default Echo echo(String phrase, String subjectRef) {
        return Echo.NOBODY;
    }

    record Echo(int inTheirWords, int asWholeMessage) {
        public static final Echo NOBODY = new Echo(0, 0);
    }
}
