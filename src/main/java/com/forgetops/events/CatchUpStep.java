package com.forgetops.events;

import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.StoreEraser;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day 17, step 1, before anything is erased: be sure that every announced copy is known. If Kafka is down or a
 * message about her could not be applied, the erasure stops here (BLOCKED, retry when fixed) instead of
 * finishing without knowing what it missed.
 */
@Component
public class CatchUpStep implements StoreEraser {

    public static final String STEP = "CATCH_UP_EVENTS";
    private final LineageCatchUp catchUp;

    public CatchUpStep(LineageCatchUp catchUp) {
        this.catchUp = catchUp;
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        return List.of("(lineage events)");
    }

    @Override
    public int order() {
        return 1;
    }

    @Override
    public String what() {
        return "Wait until every copy the company has announced is known";
    }

    @Override
    public boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return catchUp.enabled() || catchUp.pending() > 0;
    }

    /** Only reads: a legal hold doesn't stop it. */
    @Override
    public List<String> frozenBy() {
        return List.of();
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        catchUp.await(Duration.ofSeconds(30));
        long unresolved = catchUp.unresolvedFor(subjectId);
        if (unresolved > 0) {
            throw new IllegalStateException(unresolved + " announcement(s) that may be about her could not be applied. "
                    + "Look at GET /api/v1/lineage/events/dead-letters and resolve them, then retry");
        }
        return new EraseOutcome(0, false, "Every announced copy is known");
    }
}
