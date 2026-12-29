package com.forgetops.tracer;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Descendant;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.EvidenceStore;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.Redaction;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.tracer.TracerModel.Action;
import com.forgetops.tracer.TracerModel.ApplyResult;
import com.forgetops.tracer.TracerModel.Finding;
import com.forgetops.tracer.TracerModel.Profile;
import com.forgetops.tracer.TracerModel.TraceResult;
import com.forgetops.tracer.TracerModel.Verdict;
import com.forgetops.telemetry.Attr;
import com.forgetops.telemetry.Spans;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The Tracer: finds the person in text that never names her, like "my cousin, the lady in Indore
 * who got the wrong size of the blue kurta". Two stages, because LLM calls are slow:
 *
 *   1. MEANING SEARCH (cheap): every sentence in every store is embedded and compared with sentences
 *      about her. The most similar texts become candidates.
 *   2. JUDGE (slow, at most max-judged calls): the LLM decides whether each candidate really is
 *      about her, and quotes the exact phrases. Guardrails check its answer (ParaphraseJudge).
 *
 *   3. FOLLOW-UP (Day 9, at most max-follow-ups calls): copies MADE FROM a copy where she was confirmed
 *      get a second look, with what was found as a hint. Taint flows forward: the support agent's memory
 *      note "cousin in Indore had wrong size blue kurta" was written from Rahul's message, so it is
 *      judged again even if meaning search ranked it low or the first look said no.
 *
 * A phrase confirmed once is then cut out of EVERY shared copy that contains it: Rahul's message,
 * his log lines, his memory. Copies only she is in are skipped (the surgeon deletes them anyway).
 * Confirmed phrases also go into the evidence locker (encrypted under her key), so the later steps
 * (vector repair, memory, summaries) cut them too.
 */
@Service
public class Tracer {

    public static final String PURPOSE = "paraphrase";
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?])\\s+|\\n+");
    private static final Pattern BULLET = Pattern.compile("^[-*\u2022]\\s*");
    private static final Pattern CAPITALISED = Pattern.compile("\\b[A-Z][\\p{L}]{2,}\\b");
    private static final Pattern NUMBER = Pattern.compile("\\d{3,}");
    private static final Pattern WORD = Pattern.compile("[\\p{L}]{3,}|\\d{3,}");
    private static final Set<String> NOT_ANCHORS = Set.of(
            "the", "and", "from", "with", "this", "that", "hello", "please", "thanks", "order", "road", "street",
            "lane", "size", "call", "live", "lives", "customer", "name", "phone", "address", "email", "my", "hi");
    private static final int MAX_SENTENCES_PER_COPY = 60;
    private static final int EXCERPT_SENTENCES = 3;
    /** Day 19: how long a sentence's vector may stay in memory, and how many (3 KB each). */
    private static final Duration KEEP_VECTORS = Duration.ofMinutes(5);
    private static final int MOST_VECTORS = 50_000;

    private final SubjectService subjects;
    private final LineageService lineage;
    private final StoreRepository stores;
    private final NeedleFinder needleFinder;
    private final List<CopyScanner> scanners;
    private final Map<String, CopyConnector> connectors;
    private final SentenceVectors sentenceVectors;
    private final ParaphraseJudge judge;
    private final EvidenceStore evidence;
    private final double similarityFloor;
    private final int maxJudged;
    private final int maxFollowUps;

    public Tracer(SubjectService subjects, LineageService lineage, StoreRepository stores, NeedleFinder needleFinder,
                  List<CopyScanner> scanners, List<CopyConnector> connectors, EmbeddingModel embeddings,
                  ChatModel chat, EvidenceStore evidence,
                  @Value("${forgetops.tracer.similarity-floor:0.5}") double similarityFloor,
                  @Value("${forgetops.tracer.max-judged:12}") int maxJudged,
                  @Value("${forgetops.tracer.max-follow-ups:12}") int maxFollowUps) {
        this.subjects = subjects;
        this.lineage = lineage;
        this.stores = stores;
        this.needleFinder = needleFinder;
        this.scanners = scanners;
        this.connectors = connectors.stream().collect(Collectors.toMap(CopyConnector::store, Function.identity()));
        this.sentenceVectors = new SentenceVectors(embeddings, KEEP_VECTORS, MOST_VECTORS, Clock.systemUTC());
        this.judge = new ParaphraseJudge(chat);
        this.evidence = evidence;
        this.similarityFloor = similarityFloor;
        this.maxJudged = maxJudged;
        this.maxFollowUps = maxFollowUps;
    }

    // ------------------------------------------------------------------ analyse (read-only)

    private record Candidate(String store, String locator, String text, String excerpt, double score,
                             boolean herLive) {

        String key() {
            return store + " " + locator;
        }
    }

    /** Short copies are shown to the follow-up judge whole; long ones (log lines) as their best excerpt. */
    private static final int FOLLOW_UP_FULL_TEXT = 1500;

    public TraceResult analyse(UUID subjectId) {
        return Spans.in("agent tracer", now -> {
            TraceResult r = analyseNow(subjectId);
            now.put(Attr.FOUND, r.findings().size());
            return r;
        });
    }

    private TraceResult analyseNow(UUID subjectId) {
        Profile profile = profile(subjectId);
        Map<String, float[]> cache = new HashMap<>();
        cache.putAll(sentenceVectors.of(profile.sentences()));
        List<float[]> factVectors = profile.sentences().stream().map(cache::get).toList();

        String herRef = needleFinder.customerRef(subjectId);
        List<Candidate> candidates = new ArrayList<>();
        Map<String, Double> similar = new HashMap<>();       // Day 19: one sentence sits in many copies; compare it once
        for (CopyScanner scanner : scanners) {
            Map<String, String> texts = scanner.scanAll();
            Map<String, String> owners = scanner.owners(texts.keySet());
            // Day 19: ask once which copies she is in, not once per copy of every customer.
            Set<String> hers = stores.find(scanner.store()).isEmpty() ? Set.of()
                    : lineage.liveCopies(subjectId, scanner.store()).stream().map(Passport::locator).collect(Collectors.toSet());
            // Day 19: all sentences of this store in a few big calls, not one call per sentence.
            Set<String> unknown = new LinkedHashSet<>();
            Map<String, List<String>> split = new HashMap<>();
            texts.forEach((locator, text) -> {
                if (text != null && !hers.contains(locator) && !herRef.equals(owners.get(locator))) {
                    split.computeIfAbsent(text, Tracer::sentences).stream().filter(s -> !cache.containsKey(s) && !profile.ownWords().contains(s.toLowerCase(Locale.ROOT)))
                            .forEach(unknown::add);
                }
            });
            cache.putAll(sentenceVectors.of(unknown));
            texts.forEach((locator, text) -> {
                if (herRef.equals(owners.get(locator))) {
                    return;        // her own conversation: the surgeon deletes it, whoever else was mixed in
                }
                Candidate c = candidate(subjectId, scanner.store(), locator, text, profile, factVectors, cache, similar, hers,
                        split.computeIfAbsent(text == null ? "" : text, Tracer::sentences));
                if (c != null) {
                    candidates.add(c);
                }
            });
        }
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        Map<String, Candidate> byKey = new LinkedHashMap<>();
        candidates.forEach(c -> byKey.put(c.key(), c));

        // 1. First look: the most similar distinct excerpts (Rahul's chat row and his vector chunk share one).
        Map<String, Verdict> byExcerpt = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            if (byExcerpt.size() >= maxJudged || c.score() < similarityFloor) {
                break;
            }
            byExcerpt.computeIfAbsent(c.excerpt(), e -> judge.judge(profile, e, c.text(), maxCoverage(c.store())));
        }
        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            Verdict v = byExcerpt.get(c.excerpt());
            if (v != null) {
                verdicts.put(c.key(), v);
            }
        }

        // 2. Follow-up: copies made from a copy where she was confirmed, with what was found there as a hint.
        Set<String> firstPass = confirmedSpans(verdicts.values(), candidates);
        int followUps = 0;
        Set<String> seen = new LinkedHashSet<>();
        seeds:
        for (Candidate seed : candidates) {
            List<String> hint = firstPass.stream().filter(span -> contains(seed.text(), span)).toList();
            if (hint.isEmpty()) {
                continue;
            }
            seen.add(seed.key());
            for (String key : madeFrom(subjectId, seed)) {
                Candidate d = byKey.get(key);
                if (d == null || !seen.add(key) || firstPass.stream().anyMatch(span -> contains(d.text(), span))) {
                    continue;    // not readable, already looked at, or the phrase is already in it
                }
                if (followUps >= maxFollowUps) {
                    break seeds;
                }
                String text = d.text().length() <= FOLLOW_UP_FULL_TEXT ? d.text() : d.excerpt();
                Verdict v = judge.followUp(profile, text, d.text(), hint, maxCoverage(d.store()));
                followUps++;
                if (v.refersToHer() || !verdicts.containsKey(key)) {
                    verdicts.put(key, v);    // a "no" never overrides what the first look found
                }
            }
        }

        // 3. Every confirmed phrase is cut wherever it appears, so it must be small enough in EVERY copy.
        Set<String> confirmed = confirmedSpans(verdicts.values(), candidates);

        List<Finding> findings = new ArrayList<>();
        for (Candidate c : candidates) {
            Verdict v = verdicts.get(c.key());
            List<String> here = ParaphraseJudge.withoutOverlaps(
                    confirmed.stream().filter(span -> contains(c.text(), span)).toList());
            boolean flagged = (v != null && v.refersToHer()) || !here.isEmpty();
            if (!flagged) {
                if (v != null) {
                    String verdict = (v.rejected() == null ? "NO" : "NO (guardrail: " + v.rejected() + ")")
                            + (v.followUp() ? " [follow-up]" : "");
                    findings.add(new Finding(c.store(), c.locator(), round(c.score()), verdict, List.of(),
                            v.reason(), Action.NONE));
                }
                continue;
            }
            boolean cleanYes = v != null && v.refersToHer() && v.rejected() == null;
            int covered = ParaphraseJudge.covered(c.text(), here);
            Action action;
            if (!cleanYes && here.isEmpty()) {
                action = Action.NEEDS_HUMAN;                 // the judge said yes, but a guardrail stopped it
            } else if (SurgeonConfig.REDACTS_SHARED_COPIES.contains(c.store())) {
                action = here.isEmpty() || covered > maxCoverage(c.store()) * c.text().length()
                        ? Action.NEEDS_HUMAN : Action.CUT_OUT;
            } else {
                action = c.herLive() ? Action.ALREADY_TRACKED : Action.ADOPT;
            }
            String verdict = v == null ? "YES (same phrase as a judged text)"
                    : (v.rejected() != null ? "YES (" + v.rejected() + ")"
                    : v.reason().startsWith(ParaphraseJudge.CARRIED_OVER) ? "YES (words carried over)" : "YES")
                    + (v.followUp() ? " [follow-up]" : "");
            findings.add(new Finding(c.store(), c.locator(), round(c.score()), verdict, here,
                    v == null ? "" : v.reason(), action));
        }
        return new TraceResult(byExcerpt.size(), followUps, findings);
    }

    /**
     * Phrases from clean YES verdicts that are small enough in every copy holding them.
     * (Quoting all of Rahul's message is "small" inside a long log line, but it IS his whole chat message.)
     */
    private Set<String> confirmedSpans(Collection<Verdict> verdicts, List<Candidate> candidates) {
        Set<String> confirmed = new LinkedHashSet<>();
        verdicts.stream().filter(Verdict::confirmed).forEach(v -> confirmed.addAll(v.spans()));
        confirmed.removeIf(span -> candidates.stream()
                .anyMatch(c -> contains(c.text(), span)
                        && span.length() > maxCoverage(c.store()) * c.text().length()));
        return confirmed;
    }

    /** "store locator" of every copy derived (at any depth) from the other people's passports in this copy. */
    private Set<String> madeFrom(UUID subjectId, Candidate seed) {
        Set<String> out = new LinkedHashSet<>();
        if (stores.find(seed.store()).isEmpty()) {
            return out;
        }
        for (Occupant o : lineage.occupants(seed.store(), seed.locator()).subjects()) {
            if (o.subjectId().equals(subjectId) || o.status() != PassportStatus.LIVE) {
                continue;
            }
            for (Descendant d : lineage.descendants(o.passportId())) {
                out.add(d.passport().store() + " " + d.passport().locator());
            }
        }
        return out;
    }

    /** People's own words may lose at most 60% to a cut; machine-written text may be cut whole. */
    private double maxCoverage(String store) {
        return scanners.stream().anyMatch(s -> s.store().equals(store) && s.machineWritten())
                ? ParaphraseJudge.MACHINE_COVERAGE : ParaphraseJudge.MAX_COVERAGE;
    }

    /** null = not a candidate (empty, or a copy only she is in: the surgeon deletes those anyway). */
    private Candidate candidate(UUID subjectId, String store, String locator, String text, Profile profile,
                                List<float[]> factVectors, Map<String, float[]> cache, Map<String, Double> similar,
                                Set<String> hers, List<String> all) {
        if (text == null || text.isBlank()) {
            return null;
        }
        boolean herLive = hers.contains(locator);
        if (herLive && lineage.occupants(store, locator).subjects().stream()
                .noneMatch(o -> !o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE)) {
            return null;
        }
        List<String> sentences = all.stream()
                .filter(s -> !profile.ownWords().contains(s.toLowerCase(Locale.ROOT)))
                .toList();
        if (sentences.isEmpty()) {
            return null;
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        for (String s : sentences) {
            scores.put(s, similar.computeIfAbsent(s, x -> {
                float[] v = embed(x, cache);
                return factVectors.stream().mapToDouble(f -> cosine(v, f)).max().orElse(0);
            }));
        }
        List<String> top = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(EXCERPT_SENTENCES)
                .map(Map.Entry::getKey)
                .toList();
        String excerpt = sentences.stream().filter(top::contains).collect(Collectors.joining("\n"));
        double score = scores.get(top.getFirst());
        return new Candidate(store, locator, text, excerpt, score, herLive);
    }

    // ------------------------------------------------------------------ apply (the saga step)

    public ApplyResult apply(UUID subjectId) {
        return apply(subjectId, List.of());
    }

    /** frozenStores: under a legal hold. A rephrasing found there is adopted, never cut (Day 10). */
    public ApplyResult apply(UUID subjectId, Collection<String> frozenStores) {
        TraceResult result = analyse(subjectId);
        int cut = 0;
        int adopted = 0;
        int human = 0;
        int kept = 0;
        for (Finding f : result.findings()) {
            Action action = f.action();
            CopyConnector target = connectors.get(f.store());
            if (action == Action.CUT_OUT && target != null && !target.editable()) {
                action = Action.NEEDS_HUMAN;        // e.g. an invoice: never edited, so a person decides
            } else if (action == Action.CUT_OUT && frozenStores.contains(f.store())) {
                action = Action.ADOPT;              // a legal hold: cut later, by that store's own step
            }
            switch (action) {
                case CUT_OUT -> {
                    kept += evidence.keep(subjectId, f.spans(), f.store() + " " + f.locator());
                    CopyConnector connector = connectors.get(f.store());
                    connector.redact(List.of(f.locator()), f.spans());
                    boolean leftover = connector.read(List.of(f.locator())).values().stream()
                            .anyMatch(text -> Redaction.containsAny(text, f.spans()));
                    if (leftover) {
                        throw new IllegalStateException("A rephrased mention is still inside a copy in " + f.store());
                    }
                    adoptIfUntracked(subjectId, f);
                    cut++;
                }
                case ADOPT, ALREADY_TRACKED -> {
                    // Its own step (e.g. the vector repair) cuts the phrases, reading them from the locker.
                    kept += evidence.keep(subjectId, f.spans(), f.store() + " " + f.locator());
                    if (action == Action.ADOPT) {
                        adoptIfUntracked(subjectId, f);
                        adopted++;
                    }
                }
                case NEEDS_HUMAN -> human++;
                default -> {
                    // NONE: not her.
                }
            }
        }
        sentenceVectors.forget(profile(subjectId).sentences());
        return new ApplyResult(result.judged(), result.followUps(), cut, adopted, human, kept);
    }

    /** So the surgeon and the final recount know she was in this copy (and the receipt can say so). */
    private void adoptIfUntracked(UUID subjectId, Finding f) {
        boolean herLive = lineage.occupants(f.store(), f.locator()).subjects().stream()
                .anyMatch(o -> o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
        if (!herLive) {
            lineage.adopt(subjectId, f.store(), f.locator(), PURPOSE);
        }
    }

    // ------------------------------------------------------------------ her profile

    Profile profile(UUID subjectId) {
        List<String> facts = new ArrayList<>();
        Set<String> sentences = new LinkedHashSet<>();
        Set<String> anchors = new LinkedHashSet<>();
        Set<String> ownWords = new LinkedHashSet<>();

        for (RecordView record : subjects.readRecords(subjectId)) {
            if (record.readable() && record.value() != null) {
                facts.add(record.field() + ": " + record.value());
                sentences.add(record.value());
                Matcher m = WORD.matcher(record.value());
                while (m.find()) {
                    addAnchor(anchors, m.group());
                }
            }
        }
        for (String message : needleFinder.originalTexts(subjectId)) {
            facts.add("said: " + truncate(message, 300));
            for (String s : sentences(message)) {
                sentences.add(s);
                ownWords.add(s.toLowerCase(Locale.ROOT));
                Matcher cap = CAPITALISED.matcher(s);
                while (cap.find()) {
                    if (cap.start() > 0) {          // the first word of a sentence is capitalised anyway
                        addAnchor(anchors, cap.group());
                    }
                }
                Matcher num = NUMBER.matcher(s);
                while (num.find()) {
                    addAnchor(anchors, num.group());
                }
            }
        }
        // What the support agent remembers about her (exclusive memory copies).
        CopyConnector memory = connectors.get("agent.memory");
        if (memory != null) {
            List<String> locators = lineage.liveCopies(subjectId, "agent.memory").stream().map(Passport::locator).toList();
            if (!locators.isEmpty()) {
                for (String fact : memory.read(locators).values()) {
                    facts.add("remembered: " + fact);
                    sentences.add(fact);
                }
            }
        }
        return new Profile(facts, List.copyOf(sentences), anchors, ownWords);
    }

    private static void addAnchor(Set<String> anchors, String word) {
        if (!NOT_ANCHORS.contains(word.toLowerCase(Locale.ROOT))) {
            anchors.add(word);
        }
    }

    // ------------------------------------------------------------------ helpers

    static List<String> sentences(String text) {
        return SENTENCE_BREAK.splitAsStream(text)
                .map(String::trim)
                .map(s -> BULLET.matcher(s).replaceFirst(""))   // "- a bullet" -> "a bullet" (still a substring)
                .filter(s -> s.length() >= 12)
                .map(s -> truncate(s, 400))
                .limit(MAX_SENTENCES_PER_COPY)
                .toList();
    }

    private float[] embed(String text, Map<String, float[]> cache) {
        return cache.computeIfAbsent(text, sentenceVectors::of);
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    private static boolean contains(String text, String span) {
        return text.toLowerCase(Locale.ROOT).contains(span.toLowerCase(Locale.ROOT));
    }

    private static double round(double x) {
        return Math.round(x * 1000) / 1000.0;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
