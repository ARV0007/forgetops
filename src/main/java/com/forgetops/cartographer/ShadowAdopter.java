package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.AdoptResult;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.StoreEraser;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Saga step 5, before everything else: hunt for copies nobody tracked and adopt them, so the
 * steps after it (traces, vectors, chat...) erase them like any other copy. Shadows in places
 * without a connector get a store and a passport too: the final recount then reports them as
 * gaps instead of silently forgetting they exist.
 *
 * Idempotent: once adopted, a copy has a LIVE passport and is no longer a shadow.
 */
@Component
public class ShadowAdopter implements StoreEraser {

    public static final String STEP = "ADOPT_SHADOWS";

    private final Cartographer cartographer;

    public ShadowAdopter(Cartographer cartographer) {
        this.cartographer = cartographer;
    }

    /** An untracked copy has no known purpose, so a purpose withdrawal can't claim it. */
    @Override
    public boolean fullErasureOnly() {
        return true;
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        return List.of(Cartographer.SHADOWS);
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public String what() {
        return "Adopt copies nobody tracked (found by the Cartographer), so the steps below erase them too";
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        AdoptResult result = cartographer.adopt(subjectId, cartographer.hunt(subjectId));
        String leftover = result.leftForAHuman() == 0 ? ""
                : "; %d possible match(es) left for a human to check".formatted(result.leftForAHuman());
        if (result.adopted() == 0) {
            return new EraseOutcome(0, true, "No untracked copies left to adopt" + leftover);
        }
        return new EraseOutcome(result.adopted(), false,
                "Adopted %d untracked copy(ies): %s%s".formatted(result.adopted(), result.byStore(), leftover));
    }
}
