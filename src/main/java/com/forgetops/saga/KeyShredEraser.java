package com.forgetops.saga;

import com.forgetops.evidence.EvidenceLocker;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.ShredResult;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day 1's crypto-shredding, wrapped as a saga step. It always runs LAST: the steps that come
 * before it (and the surgical ones on later days) may still need the key to decrypt the
 * person's details in order to FIND her in other stores. Destroy the key first and you can
 * no longer recognise her data anywhere else.
 */
@Component
public class KeyShredEraser implements StoreEraser {

    public static final String STEP = "SHRED_KEY";

    private final SubjectService subjects;

    public KeyShredEraser(SubjectService subjects) {
        this.subjects = subjects;
    }

    @Override
    public String step() {
        return STEP;
    }

    @Override
    public List<String> stores() {
        // Day 9: ForgetOps' own notes about her (the evidence locker) are encrypted under the same key.
        return List.of(SubjectService.RECORD_STORE, "backups.postgres", EvidenceLocker.STORE);
    }

    @Override
    public int order() {
        return 1000;
    }

    @Override
    public String what() {
        return "Destroy the person's key in the key vault, making every encrypted record, backup and"
                + " ForgetOps' own evidence notes unreadable";
    }

    /** The key itself must go even if no record is registered: an unknown backup may still hold her data. */
    @Override
    public boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return !subjects.get(subjectId).hasBeenShredded() || StoreEraser.super.hasWork(subjectId, liveByStore);
    }

    /** Idempotent: destroying a key that is already gone is fine (OpenBao answers 404, we treat it as done). */
    /** One key covers ALL her encrypted fields: it can't be shredded "for marketing only". */
    @Override
    public boolean fullErasureOnly() {
        return true;
    }

    /**
     * Every later step finds her by her decrypted details. While any hold is active, some step is still
     * waiting to run, so the key must stay until the last hold is released.
     */
    @Override
    public boolean waitsForEveryHold() {
        return true;
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        boolean wasAlreadyShredded = subjects.get(subjectId).hasBeenShredded();
        ShredResult result = subjects.shred(subjectId);
        if (result.keyStillExists()) {
            // Temporal will retry this step; maybe the key vault was briefly unavailable.
            throw new IllegalStateException("The key vault still has key " + result.keyName());
        }
        boolean alreadyDone = wasAlreadyShredded && result.copiesNeutralized() == 0;
        return new EraseOutcome(result.copiesNeutralized(), alreadyDone,
                "Key %s destroyed in %s; %d record(s) now unreadable; %d copies neutralized".formatted(
                        result.keyName(), result.keyVault(), result.recordsNowUnreadable(),
                        result.copiesNeutralized()));
    }
}
