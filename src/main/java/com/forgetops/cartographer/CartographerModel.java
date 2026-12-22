package com.forgetops.cartographer;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class CartographerModel {

    private CartographerModel() {
    }

    /**
     * A table or file the Cartographer is looking at: its columns and a few sample rows.
     * For a plain text file the only column is "line".
     */
    public record LocationProfile(String name, String kind, List<String> columns, List<Map<String, String>> samples) {
    }

    /** The verdict on one place nobody registered as a store. */
    public record DiscoveredLocation(String name, String kind, boolean personal, List<String> personalColumns,
                                     String decidedBy, String reason, String model, Instant discoveredAt) {
    }

    /** CONFIRMED: a unique detail (phone, e-mail, id, her own words) or two weaker ones. POSSIBLE: one weaker one. */
    public enum Confidence { CONFIRMED, POSSIBLE }

    /**
     * A copy of the person that no LIVE passport of hers points at. matchedKinds says WHAT matched
     * (e.g. "phone", "record:name"), never the value itself.
     * resurfaced = she had a passport here that says ERASED, yet her data is still inside.
     */
    public record Shadow(String store, String locator, boolean knownStore, Confidence confidence,
                         List<String> matchedKinds, boolean resurfaced, boolean sharedWithOthers) {
    }

    public record AdoptResult(int adopted, Map<String, Integer> byStore, int leftForAHuman) {
    }
}
