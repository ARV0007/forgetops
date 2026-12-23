package com.forgetops.surgeon;

import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.saga.ErasureModel.EraseOutcome;
import com.forgetops.saga.ErasureModel.StepScope;
import com.forgetops.saga.StoreEraser;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Day 10: STOP USING her copies in a store, without changing or deleting any of them.
 *
 * Why a separate step: a legal hold says "preserve this data", not "keep using it". If she withdrew
 * marketing consent and her contacts are frozen by a hold, the deletion must wait, but the campaigns
 * must stop now (DPDP Act s.6(4): processing ceases on withdrawal; GDPR Art. 18: restriction).
 * So this step is decided by the store's Counsel decisions, yet frozen by no hold.
 *
 * It changes a separate list (e.g. the suppression list), never her rows, so its "store" is a pseudo-store.
 */
public class RestrictEraser implements StoreEraser {

    private final String step;
    private final int order;
    private final String what;
    private final CopyConnector connector;
    private final LineageService lineage;

    public RestrictEraser(String step, int order, String what, CopyConnector connector, LineageService lineage) {
        this.step = step;
        this.order = order;
        this.what = what;
        this.connector = connector;
        this.lineage = lineage;
    }

    @Override
    public String step() {
        return step;
    }

    /** What it writes to: a restriction list next to the store, not the store's copies. */
    @Override
    public List<String> stores() {
        return List.of(connector.store() + ".restriction");
    }

    @Override
    public List<String> decidedBy() {
        return List.of(connector.store());
    }

    @Override
    public List<String> frozenBy() {
        return List.of();
    }

    @Override
    public boolean scopedByPurpose() {
        return true;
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
    public boolean hasWork(UUID subjectId, Map<String, Integer> liveByStore) {
        return liveByStore.getOrDefault(connector.store(), 0) > 0;
    }

    @Override
    public EraseOutcome erase(UUID subjectId) {
        return erase(subjectId, StepScope.everything());
    }

    @Override
    public EraseOutcome erase(UUID subjectId, StepScope scope) {
        List<String> locators = lineage.liveCopies(subjectId, connector.store()).stream()
                .filter(p -> scope.allPurposes() || scope.purposes().contains(p.purpose()))
                .map(Passport::locator).distinct().toList();
        int added = locators.isEmpty() ? 0 : connector.restrict(locators);
        return new EraseOutcome(added, added == 0,
                added == 0 ? "Nothing new to restrict in " + connector.store()
                        : "Stopped using %d of her copies in %s (kept as they are)".formatted(added, connector.store()));
    }
}
