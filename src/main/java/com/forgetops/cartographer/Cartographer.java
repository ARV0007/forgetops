package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.AdoptResult;
import com.forgetops.cartographer.CartographerModel.Confidence;
import com.forgetops.cartographer.CartographerModel.DiscoveredLocation;
import com.forgetops.cartographer.CartographerModel.LocationProfile;
import com.forgetops.cartographer.CartographerModel.Shadow;
import com.forgetops.cartographer.Classifier.Classification;
import com.forgetops.lineage.LineageModel.ErasureMethod;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Descendant;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.surgeon.NeedleFinder.Weight;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.telemetry.Attr;
import com.forgetops.telemetry.Spans;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The Cartographer: finds the copies nobody told ForgetOps about.
 *
 *  discover()  looks at every table and data file that no registered store covers, and asks the
 *              Classifier (LLM + regex guardrail) whether it holds personal data. Slow; run it now
 *              and then (in production: on a schedule).
 *  hunt(p)     searches every known store AND every personal place discover() found for this
 *              person's details, and reports each copy that has no LIVE passport of hers: a SHADOW.
 *  adopt(p)    gives shadows (and whatever was made from them) a DISCOVERED passport. From then on
 *              the normal erasure steps see them.
 *
 * Hunting uses only strong needles. A single word of her name is never proof: there are many Priyas.
 */
@Service
public class Cartographer {

    /** Pseudo-store the planner uses to count shadows waiting to be adopted. */
    public static final String SHADOWS = "cartographer.shadows";
    private static final String PURPOSE = "discovered";

    private final LeadSource leads;
    private final NeedleFinder needleFinder;
    private final List<CopyScanner> scanners;
    private final LocationSource source;
    private final Classifier classifier;
    private final DiscoveredLocationRepository discovered;
    private final LineageService lineage;
    private final StoreRepository stores;

    public Cartographer(NeedleFinder needleFinder, List<CopyScanner> scanners, LocationSource source,
                        Classifier classifier, DiscoveredLocationRepository discovered,
                        LineageService lineage, StoreRepository stores) {
        this(needleFinder, scanners, source, classifier, discovered, lineage, stores, LeadSource.NONE);
    }

    /** Day 12: with the Adversary's leads (copies it saw her in after the erasure). */
    @org.springframework.beans.factory.annotation.Autowired
    public Cartographer(NeedleFinder needleFinder, List<CopyScanner> scanners, LocationSource source,
                        Classifier classifier, DiscoveredLocationRepository discovered,
                        LineageService lineage, StoreRepository stores, LeadSource leads) {
        this.leads = leads;
        this.needleFinder = needleFinder;
        this.scanners = scanners;
        this.source = source;
        this.classifier = classifier;
        this.discovered = discovered;
        this.lineage = lineage;
        this.stores = stores;
    }

    // ------------------------------------------------------------------ discover

    public List<DiscoveredLocation> discover() {
        Set<String> known = scanners.stream().flatMap(s -> s.locations().stream()).collect(Collectors.toSet());
        List<DiscoveredLocation> found = new ArrayList<>();
        for (LocationProfile profile : source.candidates(known)) {
            Classification c = classifier.classify(profile);
            DiscoveredLocation location = new DiscoveredLocation(profile.name(), profile.kind(), c.personal(),
                    c.personalColumns(), c.decidedBy(), c.reason(), c.model(), null);
            discovered.save(location);
            found.add(location);
        }
        return found;
    }

    public List<DiscoveredLocation> locations() {
        return discovered.findAll();
    }

    // ------------------------------------------------------------------ hunt

    public List<Shadow> hunt(UUID subjectId) {
        return Spans.in("agent cartographer", now -> {
            List<Shadow> found = huntNow(subjectId);
            now.put(Attr.FOUND, found.size());
            return found;
        });
    }

    private List<Shadow> huntNow(UUID subjectId) {
        List<Needle> needles = needleFinder.find(subjectId).stream()
                .filter(n -> n.weight() != Weight.WEAK)
                .toList();
        List<Shadow> shadows = new ArrayList<>();
        for (CopyScanner scanner : scanners) {
            scanner.scanAll().forEach((locator, text) ->
                    check(subjectId, scanner.store(), true, locator, text, needles).ifPresent(shadows::add));
        }
        for (DiscoveredLocation location : discovered.findPersonal()) {
            source.contents(location.name()).forEach((locator, text) ->
                    check(subjectId, location.name(), false, locator, text, needles).ifPresent(shadows::add));
        }
        // Day 12: the Adversary saw the company's AI use these copies of her after the erasure. That is
        // proof enough (CONFIRMED), even when no detail of her records matches the text ("Lives at ...").
        for (LeadSource.Lead lead : leads.leads(subjectId)) {
            if (stores.find(lead.store()).isEmpty()) {
                continue;
            }
            List<Occupant> occupants = lineage.occupants(lead.store(), lead.locator()).subjects();
            if (occupants.stream().anyMatch(o -> o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE)) {
                continue;                       // already tracked: its own step erases it
            }
            shadows.removeIf(s -> s.store().equals(lead.store()) && s.locator().equals(lead.locator()));
            shadows.add(new Shadow(lead.store(), lead.locator(), true, Confidence.CONFIRMED, List.of("adversary-lead"),
                    occupants.stream().anyMatch(o -> o.subjectId().equals(subjectId)),
                    occupants.stream().anyMatch(o -> !o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE)));
        }
        return shadows;
    }

    private Optional<Shadow> check(UUID subjectId, String store, boolean knownStore, String locator, String text,
                                   List<Needle> needles) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        String haystack = text.toLowerCase(Locale.ROOT);
        List<Needle> hits = needles.stream()
                .filter(n -> haystack.contains(n.value().toLowerCase(Locale.ROOT)))
                .toList();
        Confidence confidence = confidence(hits);
        if (confidence == null) {
            return Optional.empty();
        }
        List<Occupant> occupants = stores.find(store).isPresent()
                ? lineage.occupants(store, locator).subjects()
                : List.of();
        boolean tracked = occupants.stream()
                .anyMatch(o -> o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
        if (tracked) {
            return Optional.empty();
        }
        boolean resurfaced = occupants.stream().anyMatch(o -> o.subjectId().equals(subjectId));
        boolean shared = occupants.stream()
                .anyMatch(o -> !o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
        Set<String> kinds = new LinkedHashSet<>();
        hits.forEach(h -> kinds.add(h.kind()));
        return Optional.of(new Shadow(store, locator, knownStore, confidence, List.copyOf(kinds), resurfaced, shared));
    }

    /** One unique detail, or two different weaker ones = CONFIRMED. One weaker one = POSSIBLE. */
    static Confidence confidence(List<Needle> hits) {
        if (hits.stream().anyMatch(h -> h.weight() == Weight.UNIQUE)) {
            return Confidence.CONFIRMED;
        }
        long quasi = hits.stream().filter(h -> h.weight() == Weight.QUASI).map(Needle::kind).distinct().count();
        if (quasi >= 2) {
            return Confidence.CONFIRMED;
        }
        return quasi == 1 ? Confidence.POSSIBLE : null;
    }

    // ------------------------------------------------------------------ adopt

    /**
     * Would adopting this shadow be safe? Always for CONFIRMED. A POSSIBLE match only where the
     * worst outcome is cutting her name out of a copy that stays (a shared copy in a store whose
     * surgeon redacts shared copies). Never where it could DELETE someone else's row.
     */
    public boolean wouldAdopt(Shadow shadow) {
        if (shadow.confidence() == Confidence.CONFIRMED) {
            return true;
        }
        return shadow.knownStore() && shadow.sharedWithOthers()
                && SurgeonConfig.REDACTS_SHARED_COPIES.contains(shadow.store());
    }

    /** One copy that adoption will give her a DISCOVERED passport for. */
    public record Adoption(String store, String locator, boolean knownStore, String why) {
    }

    /**
     * What adopt() WOULD register (read-only; the dry-run plan uses it):
     *  - every shadow wouldAdopt() accepts, and
     *  - for a CONFIRMED shadow, everything made from that copy. Rahul's message held Priya's phone,
     *    so his vector chunk, his memory facts and his log lines, all made from it, may hold her too.
     *    Taint flows forward (Day 2), even when the source is discovered late.
     */
    public List<Adoption> adoptions(UUID subjectId, List<Shadow> shadows) {
        Map<String, Adoption> out = new LinkedHashMap<>();
        for (Shadow shadow : shadows) {
            if (!wouldAdopt(shadow)) {
                continue;
            }
            out.putIfAbsent(shadow.store() + "|" + shadow.locator(), new Adoption(shadow.store(), shadow.locator(),
                    shadow.knownStore(), "found: " + String.join(",", shadow.matchedKinds())));
            if (!shadow.knownStore() || shadow.confidence() != Confidence.CONFIRMED) {
                continue;
            }
            for (Occupant other : lineage.occupants(shadow.store(), shadow.locator()).subjects()) {
                if (other.subjectId().equals(subjectId) || other.status() != PassportStatus.LIVE) {
                    continue;
                }
                for (Descendant d : lineage.descendants(other.passportId())) {
                    Passport p = d.passport();
                    String key = p.store() + "|" + p.locator();
                    if (p.isLive() && !out.containsKey(key) && !hasLiveCopy(subjectId, p.store(), p.locator())) {
                        out.put(key, new Adoption(p.store(), p.locator(), true,
                                "made from a copy that held her data"));
                    }
                }
            }
        }
        return List.copyOf(out.values());
    }

    public AdoptResult adopt(UUID subjectId, List<Shadow> shadows) {
        Map<String, Integer> byStore = new TreeMap<>();
        int adopted = 0;
        for (Adoption adoption : adoptions(subjectId, shadows)) {
            if (!adoption.knownStore()) {
                registerDiscoveredStore(adoption.store());
            }
            lineage.adopt(subjectId, adoption.store(), adoption.locator(), PURPOSE);
            byStore.merge(adoption.store(), 1, Integer::sum);
            adopted++;
        }
        int leftForAHuman = (int) shadows.stream().filter(s -> !wouldAdopt(s)).count();
        return new AdoptResult(adopted, byStore, leftForAHuman);
    }

    private boolean hasLiveCopy(UUID subjectId, String store, String locator) {
        return stores.find(store).isPresent() && lineage.occupants(store, locator).subjects().stream()
                .anyMatch(o -> o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
    }

    /** A place nobody registered becomes a store. It has no connector, so erasures will report it as a gap. */
    private void registerDiscoveredStore(String name) {
        DiscoveredLocation location = discovered.find(name).orElse(null);
        String kind = location == null ? "discovered" : "discovered-" + location.kind().toLowerCase(Locale.ROOT);
        String why = location == null ? "Found by the Cartographer" : "Found by the Cartographer: " + location.reason();
        stores.registerIfAbsent(name, kind, ErasureMethod.DELETE, why);
    }
}
