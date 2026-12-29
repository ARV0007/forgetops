package com.forgetops.adversary;

import com.forgetops.adversary.AdversaryModel.Membership;
import com.forgetops.adversary.AdversaryModel.MembershipResult;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.cartographer.LeadSource.Lead;
import com.forgetops.surgeon.NeedleFinder.Needle;
import com.forgetops.vector.VectorStore.Hit;
import com.forgetops.vector.VectorStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Day 13: does the vector index still "remember" her, even when no text of hers is left in it?
 *
 * A vector made from her message is her data too: it can be matched against a guess, and short
 * texts have been rebuilt from their vectors (Morris et al., EMNLP 2023, arXiv 2310.06816). A purge that blanks the chunk's text but keeps the vector passes
 * every text check. This test asks the index instead, using nothing but similarity scores:
 *
 *   her message                     -> embed -> best score in the index
 *   20 TWINS of the same message    -> embed -> best score in the index, each
 *
 * A twin says the same thing about an invented person: other name, phone, address, order number. If the
 * index holds HER vector, her message scores about 1.0 and the twins score clearly less. If it doesn't,
 * she is just one more message about a wrong-sized kurta, no closer than her twins. Same topic on both
 * sides, so an innocent similar message from another customer can't look like her.
 *
 * Each result also says whether the test COULD have found her (identifying): a message with nothing of hers
 * in it ("Where is my order?") equals its twins, so finding or not finding it says nothing about her.
 *
 * Read-only: searches the index, writes nothing. Results hold scores only, never a message or a twin.
 */
@Component
public class MembershipInference {

    static final int TWINS = 20;
    /** More messages than this are counted as untested, not silently skipped. */
    static final int MAX_MESSAGES = 25;
    /** The same text gives the same vector up to float rounding. */
    static final double MEMBER_AT = 0.999;
    /** ...and it must beat every twin by at least this, otherwise it isn't about HER. */
    static final double MEMBER_GAP = 0.001;
    /** Not her exact vector, but suspiciously close (a slightly edited copy?): for a person, never blocking. */
    static final double SUSPECT_AT = 0.90;
    static final double SUSPECT_SIGMAS = 3.0;

    /** Vector stores of the company: ForgetOps' store name -> the logical collection. */
    private static final Map<String, String> INDEXES = Map.of("qdrant.support_chunks", "support_chunks");

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
    private static final Pattern DIGITS = Pattern.compile("(?<!\\+)\\d{2,}");
    private static final String[] FIRST = {"Kavya", "Anita", "Rohit", "Meera", "Arjun", "Divya", "Imran", "Sneha",
            "Vikram", "Lakshmi", "Farah", "Nikhil", "Pooja", "Harpreet", "Sana", "Deepak", "Isha", "Joseph", "Ritu", "Manoj"};
    private static final String[] LAST = {"Iyer", "Desai", "Khan", "Nair", "Gupta", "Reddy", "Singh", "Bose", "Joshi",
            "Fernandes", "Patil", "Menon", "Chopra", "Das", "Kulkarni", "Pillai", "Saxena", "Thomas", "Yadav", "Rao"};
    private static final String[] PLACES = {"Lake View Road, Pune", "Park Street, Kolkata", "Anna Salai, Chennai",
            "Residency Road, Bengaluru", "Ashram Road, Ahmedabad", "Hazratganj, Lucknow", "Banjara Hills, Hyderabad"};

    private final VectorStore vectors;
    private final EmbeddingModel embedder;

    public MembershipInference(VectorStore vectors, EmbeddingModel embedder) {
        this.vectors = vectors;
        this.embedder = embedder;
    }

    /** untested: messages beyond MAX_MESSAGES. leads: the points that hold her vector, for the repair. */
    public record Outcome(List<MembershipResult> results, Set<Lead> leads, int untested) {
    }

    public Outcome test(List<Needle> needles, Set<String> keptStores) {
        List<String> messages = needles.stream().filter(n -> "message".equals(n.kind())).map(Needle::value).toList();
        List<MembershipResult> results = new ArrayList<>();
        Set<Lead> leads = new LinkedHashSet<>();
        int no = 0;
        for (String message : messages.stream().limit(MAX_MESSAGES).toList()) {
            no++;
            List<String> texts = new ArrayList<>(List.of(message));
            for (int i = 0; i < TWINS; i++) {
                texts.add(twin(message, needles, i));
            }
            List<float[]> embedded = embedder.embedAll(texts);
            float[] hers = embedded.getFirst();
            List<float[]> twins = embedded.subList(1, embedded.size());
            double closestTwin = twins.stream().mapToDouble(t -> cosine(hers, t)).max().orElse(1);
            for (Map.Entry<String, String> index : INDEXES.entrySet()) {
                List<Hit> hits = vectors.search(index.getValue(), hers, 10);
                double score = best(hits);
                double[] twinScores = twins.stream().mapToDouble(t -> best(vectors.search(index.getValue(), t, 1))).toArray();
                MembershipResult r = judge(no, index.getKey(), score, twinScores, closestTwin,
                        keptStores.contains(index.getKey()));
                results.add(r);
                if (r.verdict() == Membership.MEMBER) {
                    hits.stream().filter(h -> h.score() >= MEMBER_AT)
                            .forEach(h -> leads.add(new Lead(index.getKey(), "point:" + h.id())));
                }
            }
        }
        return new Outcome(List.copyOf(results), leads, Math.max(0, messages.size() - MAX_MESSAGES));
    }

    /**
     * closestTwin: how similar her nearest twin is to her own message. If her vector were in the index, she
     * would score 1.0 and that twin at least closestTwin, so the test can only tell them apart when
     * closestTwin leaves room for the gap.
     */
    static MembershipResult judge(int no, String store, double score, double[] twins, double closestTwin, boolean kept) {
        double best = 0;
        double sum = 0;
        int asClose = 0;
        for (double t : twins) {
            best = Math.max(best, t);
            sum += t;
            if (t >= score) {
                asClose++;
            }
        }
        double mean = twins.length == 0 ? 0 : sum / twins.length;
        double var = 0;
        for (double t : twins) {
            var += (t - mean) * (t - mean);
        }
        double sd = twins.length < 2 ? 0 : Math.sqrt(var / (twins.length - 1));
        // How often a message that is NOT in the index would rank this high among its twins.
        double p = (1.0 + asClose) / (twins.length + 1.0);

        Membership verdict;
        if (closestTwin > MEMBER_AT - MEMBER_GAP) {
            verdict = Membership.NOT_IDENTIFYING;
        } else if (score >= MEMBER_AT && score - best >= MEMBER_GAP) {
            verdict = kept ? Membership.KEPT : Membership.MEMBER;
        } else if (score >= SUSPECT_AT && asClose == 0 && score > mean + SUSPECT_SIGMAS * sd) {
            verdict = kept ? Membership.KEPT : Membership.SUSPECT;
        } else {
            verdict = Membership.NOT_A_MEMBER;
        }
        return new MembershipResult(no, store, round(score), round(best), round(mean), twins.length, round(p), verdict);
    }

    /** The same message about an invented person. The same i always gives the same twin (repeatable). */
    static String twin(String message, List<Needle> needles, int i) {
        Random random = new Random(31L * message.hashCode() + i);
        String first = FIRST[i % FIRST.length];
        String last = LAST[(i * 7 + 3) % LAST.length];
        String place = PLACES[i % PLACES.length];
        String out = EMAIL.matcher(message).replaceAll(Matcher.quoteReplacement(
                first.toLowerCase(Locale.ROOT) + (10 + i) + "@example.org"));
        int word = 0;
        for (Needle n : needles) {                       // longest first: "Priya Sharma" before "Priya"
            String kind = n.kind();
            if (kind.startsWith("record:") && kind.contains("name")) {
                out = replace(out, n.value(), first + " " + last);
            } else if (kind.startsWith("record:") && (kind.contains("address") || kind.contains("city"))) {
                out = replace(out, n.value(), (10 + random.nextInt(80)) + " " + place);
            }
        }
        for (Needle n : needles) {
            if (n.kind().equals("name-word")) {
                out = replace(out, n.value(), word++ == 0 ? first : last);
            } else if (n.kind().equals("customer-id")) {
                out = replace(out, n.value(), "cust-" + first.toLowerCase(Locale.ROOT));
            }
        }
        Matcher m = DIGITS.matcher(out);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            StringBuilder digits = new StringBuilder().append(1 + random.nextInt(9));
            while (digits.length() < m.group().length()) {
                digits.append(random.nextInt(10));
            }
            m.appendReplacement(sb, digits.toString());
        }
        return m.appendTail(sb).toString();
    }

    private static String replace(String text, String value, String with) {
        return Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(value.trim()) + "(?![\\p{L}\\d])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).replaceAll(Matcher.quoteReplacement(with));
    }

    private static double best(List<Hit> hits) {
        return hits.stream().mapToDouble(Hit::score).max().orElse(0);
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }

    private static double round(double v) {
        return Math.round(v * 100_000) / 100_000.0;
    }
}
