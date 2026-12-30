package com.forgetops.surgeon;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.StoreEraser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One erase step for one store, done through that store's connector. The key question for
 * every copy is: is she the only person in it?
 *
 *   EXCLUSIVE copy (only her)          -> delete it
 *   SHARED copy (her + someone else)   -> depends on the store's surgery:
 *       DELETE_ALL        delete it anyway (caches: they rebuild themselves on the next question)
 *       DELETE_OR_REDACT  keep it, remove her parts and cut her details out of the rest (the connector's
 *                         excise: in a summary her own lines go, everyone else's stay byte-for-byte),
 *                         then CHECK nothing of hers is left
 *       REGENERATE        rebuild it from what's left, for exclusive ones too (for stores that keep
 *                         no per-part owners; summaries used this until Day 9)
 *
 * Passports follow the physical truth: a deleted copy is ERASED for everyone in it; a redacted
 * copy is ERASED only for her (Rahul's reply is still Rahul's reply).
 */
public class SurgeonEraser implements StoreEraser {

    public enum Surgery { DELETE_ALL, DELETE_OR_REDACT, REGENERATE }

    private final String step;
    private final int order;
    private final String what;
    private final Surgery surgery;
    private final CopyConnector connector;
    private final LineageService lineage;
    private final NeedleFinder needleFinder;

    public SurgeonEraser(String step, int order, String what, Surgery surgery, CopyConnector connector,
                         LineageService lineage, NeedleFinder needleFinder) {
        this.step = step;
        this.order = order;
        this.what = what;
        this.surgery = surgery;
        this.connector = connector;
        this.lineage = lineage;
        this.needleFinder = needleFinder;
    }

    @Override
    public String step() {
        return step;
    }

    @Override
    public List<String> stores() {
        return List.of(connector.store());
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public String what() {
        return what;
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        return erase(subjectId, StepScope.everything());
    }

    /** Day 10: a surgeon works passport by passport, so it can leave the purposes she didn't withdraw alone. */
    @Override
    public boolean scopedByPurpose() {
        return true;
    }

    @Override
    public EraseOutcome erase(UUID subjectId, StepScope scope) {
        String store = connector.store();
        if (scope.frozen(store)) {
            throw new IllegalStateException(store + " is under a legal hold; " + step + " must not run");
        }
        List<Passport> mine = lineage.liveCopies(subjectId, store).stream()
                .filter(p -> scope.allPurposes() || scope.purposes().contains(p.purpose()))
                .toList();
        if (mine.isEmpty()) {
            return new EraseOutcome(0, true, "Nothing of hers left in " + store + ": an earlier attempt already did it");
        }
        List<String> all = mine.stream().map(Passport::locator).distinct().toList();

        if (surgery == Surgery.REGENERATE) {
            int rebuilt = connector.regenerate(all);
            lineage.markErasedCopies(store, all);
            return new EraseOutcome(mine.size(), false,
                    "Rebuilt %d copy(ies) from what's left, without her".formatted(rebuilt));
        }
        if (surgery == Surgery.DELETE_ALL) {
            long shared = countShared(subjectId, mine);   // count before the passports change
            int deleted = deleteAndLook(all);
            lineage.markErasedCopies(store, all);
            return new EraseOutcome(mine.size(), false,
                    "Deleted %d copy(ies), %d of them shared with others (they rebuild on demand)".formatted(
                            deleted, shared));
        }

        // DELETE_OR_REDACT
        List<Passport> exclusive = new ArrayList<>();
        List<Passport> shared = new ArrayList<>();
        for (Passport p : mine) {
            (isShared(subjectId, p) ? shared : exclusive).add(p);
        }
        // Shared copies FIRST: the needles come partly from her own copies, which are deleted next.
        int redacted = 0;
        if (!shared.isEmpty()) {
            List<String> needles = needleFinder.needlesFor(subjectId);
            List<String> sharedLocators = shared.stream().map(Passport::locator).distinct().toList();
            redacted = connector.excise(sharedLocators, needleFinder.customerRef(subjectId), needles);
            Map<String, String> after = connector.read(sharedLocators);
            boolean leftovers = after.values().stream().anyMatch(text -> Redaction.containsAny(text, needles));
            if (leftovers) {
                // Temporal retries this step; if it keeps happening, the saga goes BLOCKED.
                throw new IllegalStateException("Her details are still inside a shared copy in " + store);
            }
            lineage.markErased(shared.stream().map(Passport::id).toList());
            // A copy the connector had to replace (an old summary rebuilt) is gone for everyone in it.
            List<String> vanished = sharedLocators.stream().filter(l -> !after.containsKey(l)).toList();
            lineage.markErasedCopies(store, vanished);
        }
        int deleted = 0;
        if (!exclusive.isEmpty()) {
            List<String> exclusiveLocators = exclusive.stream().map(Passport::locator).distinct().toList();
            deleted = deleteAndLook(exclusiveLocators);
            lineage.markErasedCopies(store, exclusiveLocators);
        }
        return new EraseOutcome(mine.size(), false,
                "Deleted %d copy(ies) only she was in; cut her out of %d shared copy(ies) (%d changed)".formatted(
                        deleted, shared.size(), redacted));
    }

    /**
     * Day 23: a delete that reports success is not yet a deleted copy (the canary person found that out). Look, and
     * only then may the caller mark anything as erased. Temporal retries this step; if it keeps happening: BLOCKED.
     */
    private int deleteAndLook(List<String> locators) {
        int deleted = connector.delete(locators);
        int left = connector.read(locators).size();
        if (left > 0) {
            throw new IllegalStateException(left + " of " + locators.size() + " copies are still in "
                    + connector.store() + " although it says they were deleted");
        }
        return deleted;
    }

    /** Someone else (still LIVE) is in this copy too. */
    private boolean isShared(UUID subjectId, Passport passport) {
        return lineage.occupants(connector.store(), passport.locator()).subjects().stream()
                .anyMatch(o -> o.status() == PassportStatus.LIVE && !o.subjectId().equals(subjectId));
    }

    private long countShared(UUID subjectId, List<Passport> mine) {
        return mine.stream().filter(p -> isShared(subjectId, p)).count();
    }
}
