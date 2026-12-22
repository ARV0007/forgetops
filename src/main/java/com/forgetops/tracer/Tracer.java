package com.forgetops.tracer;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportStatus;
import com.forgetops.lineage.LineageService;
import com.forgetops.lineage.LineageViews.Occupant;
import com.forgetops.lineage.StoreRepository;
import com.forgetops.subject.SubjectService;
import com.forgetops.subject.SubjectViews.RecordView;
import com.forgetops.surgeon.CopyConnector;
import com.forgetops.surgeon.CopyScanner;
import com.forgetops.surgeon.NeedleFinder;
import com.forgetops.surgeon.Redaction;
import com.forgetops.surgeon.SurgeonConfig;
import com.forgetops.tracer.TracerModel.Action;
import com.forgetops.tracer.TracerModel.ApplyResult;
import com.forgetops.tracer.TracerModel.Finding;
import com.forgetops.tracer.TracerModel.Profile;
import com.forgetops.tracer.TracerModel.TraceResult;
import com.forgetops.tracer.TracerModel.Verdict;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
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
 * A phrase confirmed once is then cut out of EVERY shared copy that contains it: Rahul's message,
 * his log lines, his memory. Copies only she is in are skipped (the surgeon deletes them anyway).
 */
@Service
public class Tracer {

    public static final String PURPOSE = "paraphrase";
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?])\\s+|\\n+");
    private static final Pattern CAPITALISED = Pattern.compile("\\b[A-Z][\\p{L}]{2,}\\b");
    private static final Pattern NUMBER = Pattern.compile("\\d{3,}");
    private static final Pattern WORD = Pattern.compile("[\\p{L}]{3,}|\\d{3,}");
    private static final Set<String> NOT_ANCHORS = Set.of(
            "the", "and", "from", "with", "this", "that", "hello", "please", "thanks", "order", "road", "street",
            "lane", "size", "call", "live", "lives", "customer", "name", "phone", "address", "email", "my", "hi");
    private static final int MAX_SENTENCES_PER_COPY = 60;
    private static final int EXCERPT_SENTENCES = 3;

    private final SubjectService subjects;
    private final LineageService lineage;
    private final StoreRepository stores;
    private final NeedleFinder needleFinder;
    private final List<CopyScanner> scanners;
    private final Map<String, CopyConnector> connectors;
    private final EmbeddingModel embeddings;
    private final ParaphraseJudge judge;
    private final double similarityFloor;
    private final int maxJudged;

    public Tracer(SubjectService subjects, LineageService lineage, StoreRepository stores, NeedleFinder needleFinder,
                  List<CopyScanner> scanners, List<CopyConnector> connectors, EmbeddingModel embeddings,
                  ChatModel chat,
                  @Value("${forgetops.tracer.similarity-floor:0.5}") double similarityFloor,
                  @Value("${forgetops.tracer.max-judged:12}") int maxJudged) {
        this.subjects = subjects;
        this.lineage = lineage;
        this.stores = stores;
        this.needleFinder = needleFinder;
        this.scanners = scanners;
        this.connectors = connectors.stream().collect(Collectors.toMap(CopyConnector::store, Function.identity()));
        this.embeddings = embeddings;
        this.judge = new ParaphraseJudge(chat);
        this.similarityFloor = similarityFloor;
        this.maxJudged = maxJudged;
    }

    // ------------------------------------------------------------------ analyse (read-only)

    private record Candidate(String store, String locator, String text, String excerpt, double score,
                             boolean herLive) {
    }

    public TraceResult analyse(UUID subjectId) {
        Profile profile = profile(subjectId);
        Map<String, float[]> cache = new HashMap<>();
        List<float[]> factVectors = profile.sentences().stream().map(s -> embed(s, cache)).toList();

        List<Candidate> candidates = new ArrayList<>();
        for (CopyScanner scanner : scanners) {
            scanner.scanAll().forEach((locator, text) -> {
                Candidate c = candidate(subjectId, scanner.store(), locator, text, profile, factVectors, cache);
                if (c != null) {
                    candidates.add(c);
                }
            });
        }
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());

        // Judge the most similar distinct excerpts (Rahul's chat row and his vector chunk share one).
        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            if (verdicts.size() >= maxJudged || c.score() < similarityFloor) {
                break;
            }
            verdicts.computeIfAbsent(c.excerpt(), e -> judge.judge(profile, e, c.text()));
        }
        Set<String> confirmed = new LinkedHashSet<>();
        verdicts.values().stream().filter(v -> v.refersToHer() && v.rejected() == null)
                .forEach(v -> confirmed.addAll(v.spans()));
        // A confirmed phrase is cut wherever it appears, so it must be small in EVERY copy that holds it.
        // (Quoting all of Rahul's message is "small" inside a long log line, but it IS his whole chat message.)
        confirmed.removeIf(span -> candidates.stream()
                .anyMatch(c -> contains(c.text(), span)
                        && span.length() > ParaphraseJudge.MAX_COVERAGE * c.text().length()));

        List<Finding> findings = new ArrayList<>();
        for (Candidate c : candidates) {
            Verdict v = verdicts.get(c.excerpt());
            List<String> here = confirmed.stream().filter(span -> contains(c.text(), span)).toList();
            boolean flagged = (v != null && v.refersToHer()) || !here.isEmpty();
            if (!flagged) {
                if (v != null) {
                    String verdict = v.rejected() == null ? "NO" : "NO (guardrail: " + v.rejected() + ")";
                    findings.add(new Finding(c.store(), c.locator(), round(c.score()), verdict, List.of(),
                            v.reason(), Action.NONE));
                }
                continue;
            }
            boolean cleanYes = v != null && v.refersToHer() && v.rejected() == null;
            int covered = here.stream().mapToInt(String::length).sum();
            Action action;
            if (!cleanYes && here.isEmpty()) {
                action = Action.NEEDS_HUMAN;                 // the judge said yes, but a guardrail stopped it
            } else if (SurgeonConfig.REDACTS_SHARED_COPIES.contains(c.store())) {
                action = here.isEmpty() || covered > ParaphraseJudge.MAX_COVERAGE * c.text().length()
                        ? Action.NEEDS_HUMAN : Action.CUT_OUT;
            } else {
                action = c.herLive() ? Action.ALREADY_TRACKED : Action.ADOPT;
            }
            String verdict = v == null ? "YES (same phrase as a judged text)"
                    : v.rejected() == null ? "YES" : "YES (" + v.rejected() + ")";
            findings.add(new Finding(c.store(), c.locator(), round(c.score()), verdict, here,
                    v == null ? "" : v.reason(), action));
        }
        return new TraceResult(verdicts.size(), findings);
    }

    /** null = not a candidate (empty, or a copy only she is in: the surgeon deletes those anyway). */
    private Candidate candidate(UUID subjectId, String store, String locator, String text, Profile profile,
                                List<float[]> factVectors, Map<String, float[]> cache) {
        if (text == null || text.isBlank()) {
            return null;
        }
        List<Occupant> occupants = stores.find(store).isPresent() ? lineage.occupants(store, locator).subjects() : List.of();
        boolean herLive = occupants.stream().anyMatch(o -> o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
        boolean othersLive = occupants.stream().anyMatch(o -> !o.subjectId().equals(subjectId) && o.status() == PassportStatus.LIVE);
        if (herLive && !othersLive) {
            return null;
        }
        List<String> sentences = sentences(text).stream()
                .filter(s -> !profile.ownWords().contains(s.toLowerCase(Locale.ROOT)))
                .toList();
        if (sentences.isEmpty()) {
            return null;
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        for (String s : sentences) {
            float[] v = embed(s, cache);
            scores.put(s, factVectors.stream().mapToDouble(f -> cosine(v, f)).max().orElse(0));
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
        TraceResult result = analyse(subjectId);
        int cut = 0;
        int adopted = 0;
        int human = 0;
        for (Finding f : result.findings()) {
            switch (f.action()) {
                case CUT_OUT -> {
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
                case ADOPT -> {
                    adoptIfUntracked(subjectId, f);
                    adopted++;
                }
                case NEEDS_HUMAN -> human++;
                default -> {
                    // ALREADY_TRACKED: its own step handles it. NONE: not her.
                }
            }
        }
        return new ApplyResult(result.judged(), cut, adopted, human);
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
                .map(s -> s.replaceFirst("^[-*\u2022]\\s*", ""))   // "- a bullet" -> "a bullet" (still a substring)
                .filter(s -> s.length() >= 12)
                .map(s -> truncate(s, 400))
                .limit(MAX_SENTENCES_PER_COPY)
                .toList();
    }

    private float[] embed(String text, Map<String, float[]> cache) {
        return cache.computeIfAbsent(text, embeddings::embed);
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
