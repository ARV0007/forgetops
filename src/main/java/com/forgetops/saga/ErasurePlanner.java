package com.forgetops.saga;

import com.forgetops.cartographer.Cartographer;
import com.forgetops.cartographer.Cartographer.Adoption;
import com.forgetops.cartographer.CartographerModel.Shadow;
import com.forgetops.counsel.Counsel;
import com.forgetops.counsel.CounselModel.Decision;
import com.forgetops.counsel.CounselModel.GroupDecision;
import com.forgetops.counsel.CounselModel.LegalHold;
import com.forgetops.counsel.CounselModel.Opinion;
import com.forgetops.counsel.CounselModel.RequestKind;
import com.forgetops.keyvault.KeyVault;
import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.saga.ErasureModel.ErasurePlan;
import com.forgetops.saga.ErasureModel.Gap;
import com.forgetops.saga.ErasureModel.Held;
import com.forgetops.saga.ErasureModel.PlannedStep;
import com.forgetops.saga.ErasureModel.Retained;
import com.forgetops.saga.ErasureModel.RetentionCheck;
import com.forgetops.saga.ErasureModel.VerifyResult;
import com.forgetops.subject.Subject;
import com.forgetops.subject.SubjectService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Builds the dry-run plan and does the final recount. Both are read-only.
 * The passports (Day 2) are the source of truth for "where does this person still live?";
 * Counsel (Day 10) decides, for every store and purpose, whether those copies go now, later or never.
 */
@Component
public class ErasurePlanner {

    static final String NO_ERASER = "No eraser for this store yet. ForgetOps reports it instead of pretending it is erased.";
    static final String FOUND_NO_CONNECTOR = "Found by the Cartographer in a place nobody registered. It will be tracked, "
            + "but there is no connector to erase it: someone has to delete it by hand.";
    static final String POSSIBLE_MATCH = "Possible match only (e.g. just her name). Not adopted automatically: "
            + "a human should check whether it is really her.";
    static final String CANNOT_SCOPE = "Counsel says erase these, but this store's eraser can only erase ALL of her "
            + "copies there, and some of them must stay. Needs a narrower eraser or a human.";
    static final String RETAINED_NO_ERASER = "Kept by law for now, but no eraser can remove just these copies when "
            + "the retention period ends. Someone must do it by hand then.";

    private final LineageService lineage;
    private final StoreRepository stores;
    private final SubjectService subjects;
    private final KeyVault keyVault;
    private final List<StoreEraser> erasers;
    private final Cartographer cartographer;
    private final Counsel counsel;

    public ErasurePlanner(LineageService lineage, StoreRepository stores, SubjectService subjects,
                          KeyVault keyVault, List<StoreEraser> erasers, Cartographer cartographer, Counsel counsel) {
        this.cartographer = cartographer;
        this.lineage = lineage;
        this.stores = stores;
        this.subjects = subjects;
        this.keyVault = keyVault;
        this.counsel = counsel;
        this.erasers = erasers.stream().sorted(Comparator.comparingInt(StoreEraser::order)).toList();
    }

    /** "Forget me": the Day 5-9 behaviour, now with Counsel's decisions. */
    public ErasurePlan plan(UUID subjectId) {
        return plan(subjectId, RequestKind.ERASE_ALL, List.of());
    }

    public ErasurePlan plan(UUID subjectId, RequestKind kind, List<String> purposes) {
        Opinion opinion = counsel.opinion(subjectId, kind, purposes);     // also validates the purposes
        boolean full = kind == RequestKind.ERASE_ALL;
        Map<String, Integer> live = liveByStore(subjectId);

        // Day 7: copies nobody tracked count too, but only for "forget me": an untracked copy has no
        // known purpose, so a purpose withdrawal can't claim it.
        Map<String, Integer> planning = new TreeMap<>(live);
        Map<String, Integer> forAHuman = new TreeMap<>();
        if (full) {
            List<Shadow> shadows = cartographer.hunt(subjectId);
            List<Adoption> adoptions = cartographer.adoptions(subjectId, shadows);
            adoptions.forEach(a -> planning.merge(a.store(), 1, Integer::sum));
            shadows.stream().filter(s -> !cartographer.wouldAdopt(s))
                    .forEach(s -> forAHuman.merge(s.store(), 1, Integer::sum));
            if (!adoptions.isEmpty()) {
                planning.put(Cartographer.SHADOWS, adoptions.size());
            }
        }

        Map<String, List<GroupDecision>> byStore = new TreeMap<>();
        opinion.decisions().forEach(d -> byStore.computeIfAbsent(d.store(), k -> new ArrayList<>()).add(d));
        List<LegalHold> holds = counsel.holds().active(subjectId);

        List<PlannedStep> steps = new ArrayList<>();
        List<PlannedStep> deferred = new ArrayList<>();
        List<Gap> gaps = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        for (StoreEraser eraser : erasers) {
            covered.addAll(eraser.stores());
            List<GroupDecision> groups = eraser.decidedBy().stream()
                    .flatMap(s -> byStore.getOrDefault(s, List.of()).stream()).toList();
            List<GroupDecision> toErase = groups.stream().filter(g -> g.outcome() == Decision.ERASE).toList();
            if (!full && eraser.fullErasureOnly()) {
                toErase.forEach(g -> gaps.add(new Gap(g.store(), method(g.store()), g.copies(), CANNOT_SCOPE)));
                continue;
            }
            if (!eraser.hasWork(subjectId, planning)) {
                continue;
            }
            List<String> scope = null;          // null = all of her copies in these stores
            int copies;
            if (groups.isEmpty()) {
                // A step over a pseudo-store (shadows, rephrasings), or copies the Cartographer is about to adopt.
                copies = eraser.stores().stream().mapToInt(s -> planning.getOrDefault(s, 0)).sum();
            } else {
                if (toErase.isEmpty()) {
                    continue;                   // everything here is kept, retained or not part of the request
                }
                if (toErase.size() < groups.size()) {
                    if (!eraser.scopedByPurpose()) {
                        toErase.forEach(g -> gaps.add(new Gap(g.store(), method(g.store()), g.copies(), CANNOT_SCOPE)));
                        continue;
                    }
                    scope = toErase.stream().map(GroupDecision::purpose).distinct().sorted().toList();
                }
                copies = toErase.stream().mapToInt(GroupDecision::copies).sum()
                        + eraser.stores().stream().mapToInt(s -> planning.getOrDefault(s, 0) - live.getOrDefault(s, 0)).sum();
            }
            boolean held = heldBy(holds, eraser).isPresent();
            List<PlannedStep> into = held ? deferred : steps;
            into.add(new PlannedStep(into.size() + 1, eraser.step(), eraser.stores(), copies, eraser.what(), scope));
        }

        // Stores nobody can erase: only what Counsel wants gone counts as a gap.
        Set<String> gapStores = new TreeSet<>(planning.keySet());
        gapStores.addAll(byStore.keySet());
        for (String store : gapStores) {
            if (covered.contains(store) || store.equals(Cartographer.SHADOWS)) {
                continue;
            }
            int copies = byStore.getOrDefault(store, List.of()).stream()
                    .filter(g -> g.outcome() == Decision.ERASE).mapToInt(GroupDecision::copies).sum()
                    + Math.max(0, planning.getOrDefault(store, 0) - live.getOrDefault(store, 0));
            if (copies > 0) {
                boolean registered = stores.find(store).isPresent();
                gaps.add(new Gap(store, registered ? method(store) : "UNREGISTERED", copies,
                        registered ? NO_ERASER : FOUND_NO_CONNECTOR));
            }
        }
        forAHuman.forEach((store, copies) -> gaps.add(new Gap(store, method(store), copies, POSSIBLE_MATCH)));

        List<Retained> retained = new ArrayList<>();
        Map<String, int[]> heldCopies = new LinkedHashMap<>();
        Map<String, String> heldCase = new LinkedHashMap<>();
        int kept = 0;
        for (GroupDecision d : opinion.decisions()) {
            if (d.decision() == Decision.HOLD) {
                heldCopies.computeIfAbsent(d.store(), k -> new int[1])[0] += d.copies();
                heldCase.putIfAbsent(d.store(), d.holdCase());
            }
            if (d.outcome() == Decision.KEEP || d.outcome() == Decision.RETAIN) {
                kept += d.copies();
            }
            if (d.outcome() == Decision.RETAIN) {
                String step = scopedEraserFor(d.store()).map(StoreEraser::step).orElse(null);
                if (step == null) {
                    gaps.add(new Gap(d.store(), method(d.store()), d.copies(), RETAINED_NO_ERASER));
                }
                retained.add(new Retained(d.store(), d.purpose(), d.copies(), d.ruleId(), d.retainUntil(), step));
            }
        }
        List<Held> held = new ArrayList<>();
        heldCopies.forEach((store, n) -> held.add(new Held(store, n[0], heldCase.get(store))));

        int total = planning.entrySet().stream()
                .filter(e -> !e.getKey().equals(Cartographer.SHADOWS))
                .mapToInt(Map.Entry::getValue).sum()
                + forAHuman.values().stream().mapToInt(Integer::intValue).sum();
        return new ErasurePlan(subjectId, total, steps, gaps, kind, opinion.purposes(), opinion.decisions(),
                deferred, held, retained, kept, opinion.policyVersion(), opinion.policySha256());
    }

    /** The Day 5 recount: a full erasure, the key must be gone. */
    public VerifyResult verify(UUID subjectId) {
        return verify(subjectId, RequestKind.ERASE_ALL, List.of(), true);
    }

    /**
     * Recount after the steps. A LIVE copy is only a problem if Counsel says it should be gone:
     * copies kept by law (RETAIN) or not part of her request (KEEP) are counted separately.
     */
    public VerifyResult verify(UUID subjectId, RequestKind kind, List<String> purposes, boolean keyRequired) {
        Opinion opinion = counsel.opinion(subjectId, kind, purposes);
        Map<String, Integer> shouldBeGone = new TreeMap<>();
        Map<String, Integer> kept = new TreeMap<>();
        for (GroupDecision d : opinion.decisions()) {
            boolean keep = d.outcome() == Decision.KEEP || d.outcome() == Decision.RETAIN;
            (keep ? kept : shouldBeGone).merge(d.store(), d.copies(), Integer::sum);
        }
        Subject subject = subjects.get(subjectId);
        boolean keyDestroyed = subject.hasBeenShredded() && !keyVault.keyExists(subject.keyName());
        int total = shouldBeGone.values().stream().mapToInt(Integer::intValue).sum();
        int keptTotal = kept.values().stream().mapToInt(Integer::intValue).sum();
        return new VerifyResult(total, shouldBeGone, keyDestroyed, keptTotal, kept, keyRequired);
    }

    /** What the retention timer finds when it wakes up: is the copy still required by law, held, or due? */
    public RetentionCheck recheckRetention(UUID subjectId, String store, String purpose, RequestKind kind,
                                           List<String> purposes) {
        return counsel.opinion(subjectId, kind, purposes).decisions().stream()
                .filter(d -> d.store().equals(store) && d.purpose().equals(purpose))
                .findFirst()
                .map(d -> new RetentionCheck(d.decision(), d.retainUntil(), d.copies(), d.ruleId() + ": " + d.basis()))
                .orElse(new RetentionCheck(null, null, 0, "Nothing of hers is left in " + store + " for " + purpose));
    }

    /**
     * Is this step frozen right now? Returns the case reference of the hold that freezes it.
     * Checked again by the activity just before the step runs: a hold placed after approval still counts.
     */
    public Optional<String> heldNow(UUID subjectId, StoreEraser eraser) {
        return heldBy(counsel.holds().active(subjectId), eraser);
    }

    /** Every registered store a hold freezes for her right now (handed to steps that work across stores). */
    public List<String> frozenStores(UUID subjectId) {
        List<LegalHold> holds = counsel.holds().active(subjectId);
        if (holds.isEmpty()) {
            return List.of();
        }
        return stores.findAll().stream().map(DataStore::name)
                .filter(s -> holds.stream().anyMatch(h -> h.covers(s)))
                .toList();
    }

    private static Optional<String> heldBy(List<LegalHold> holds, StoreEraser eraser) {
        for (LegalHold h : holds) {
            if (eraser.waitsForEveryHold() || eraser.frozenBy().stream().anyMatch(h::covers)) {
                return Optional.of(h.caseRef());
            }
        }
        return Optional.empty();
    }

    private Optional<StoreEraser> scopedEraserFor(String store) {
        return erasers.stream().filter(e -> e.scopedByPurpose() && e.stores().contains(store)).findFirst();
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
