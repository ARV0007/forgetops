package com.forgetops.saga;

import com.forgetops.cartographer.Cartographer;
import com.forgetops.cartographer.Cartographer.Adoption;
import com.forgetops.cartographer.CartographerModel.Shadow;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.Gap;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Builds the dry-run plan and does the final recount. Both are read-only.
 * The passports (Day 2) are the source of truth for "where does this person still live?".
 */
@Component
public class ErasurePlanner {

    static final String NO_ERASER = "No eraser for this store yet. ForgetOps reports it instead of pretending it is erased.";
    static final String FOUND_NO_CONNECTOR = "Found by the Cartographer in a place nobody registered. It will be tracked, "
            + "but there is no connector to erase it: someone has to delete it by hand.";
    static final String POSSIBLE_MATCH = "Possible match only (e.g. just her name). Not adopted automatically: "
            + "a human should check whether it is really her.";

    private final LineageService lineage;
    private final StoreRepository stores;
    private final SubjectService subjects;
    private final KeyVault keyVault;
    private final List<StoreEraser> erasers;

    private final Cartographer cartographer;

    public ErasurePlanner(LineageService lineage, StoreRepository stores, SubjectService subjects,
                          KeyVault keyVault, List<StoreEraser> erasers, Cartographer cartographer) {
        this.cartographer = cartographer;
        this.lineage = lineage;
        this.stores = stores;
        this.subjects = subjects;
        this.keyVault = keyVault;
        this.erasers = erasers.stream().sorted(Comparator.comparingInt(StoreEraser::order)).toList();
    }

    public ErasurePlan plan(UUID subjectId) {
        Map<String, Integer> live = liveByStore(subjectId);

        // Day 7: copies nobody tracked count too. The ones the Cartographer will adopt are added to
        // their store (so that store's step gets planned); uncertain ones go to a human as gaps.
        Map<String, Integer> planning = new TreeMap<>(live);
        Map<String, Integer> forAHuman = new TreeMap<>();
        List<Shadow> shadows = cartographer.hunt(subjectId);
        List<Adoption> adoptions = cartographer.adoptions(subjectId, shadows);
        adoptions.forEach(a -> planning.merge(a.store(), 1, Integer::sum));
        shadows.stream().filter(s -> !cartographer.wouldAdopt(s))
                .forEach(s -> forAHuman.merge(s.store(), 1, Integer::sum));
        if (!adoptions.isEmpty()) {
            planning.put(Cartographer.SHADOWS, adoptions.size());
        }

        List<PlannedStep> steps = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        for (StoreEraser eraser : erasers) {
            covered.addAll(eraser.stores());
            if (eraser.hasWork(subjectId, planning)) {
                int copies = eraser.stores().stream().mapToInt(s -> planning.getOrDefault(s, 0)).sum();
                steps.add(new PlannedStep(steps.size() + 1, eraser.step(), eraser.stores(), copies, eraser.what()));
            }
        }
        List<Gap> gaps = new ArrayList<>();
        planning.forEach((store, copies) -> {
            if (copies > 0 && !covered.contains(store)) {
                boolean registered = stores.find(store).isPresent();
                gaps.add(new Gap(store, registered ? method(store) : "UNREGISTERED", copies,
                        registered ? NO_ERASER : FOUND_NO_CONNECTOR));
            }
        });
        forAHuman.forEach((store, copies) -> gaps.add(new Gap(store, method(store), copies, POSSIBLE_MATCH)));
        int total = planning.entrySet().stream()
                .filter(e -> !e.getKey().equals(Cartographer.SHADOWS))
                .mapToInt(Map.Entry::getValue).sum()
                + forAHuman.values().stream().mapToInt(Integer::intValue).sum();
        return new ErasurePlan(subjectId, total, steps, gaps);
    }

    public VerifyResult verify(UUID subjectId) {
        Map<String, Integer> live = liveByStore(subjectId);
        Subject subject = subjects.get(subjectId);
        boolean keyDestroyed = subject.hasBeenShredded() && !keyVault.keyExists(subject.keyName());
        int total = live.values().stream().mapToInt(Integer::intValue).sum();
        return new VerifyResult(total, live, keyDestroyed);
    }

    /** Store name -> number of LIVE copies of this person in it (stores with 0 are left out). */
    Map<String, Integer> liveByStore(UUID subjectId) {
        Map<String, Integer> live = new TreeMap<>();
        lineage.lineage(subjectId).copiesByStore().forEach((store, copies) -> {
            int n = (int) copies.stream().filter(Passport::isLive).count();
            if (n > 0) {
                live.put(store, n);
            }
        });
        return live;
    }

    private String method(String store) {
        return stores.find(store).map(DataStore::erasureMethod).map(Enum::name).orElse("UNREGISTERED");
    }
}
