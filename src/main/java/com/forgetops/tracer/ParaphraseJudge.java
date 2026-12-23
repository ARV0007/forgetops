package com.forgetops.tracer;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.tracer.TracerModel.Profile;
import com.forgetops.tracer.TracerModel.Verdict;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The LLM decides whether an excerpt talks about this person, even without her name.
 * Embeddings can only say "this sounds similar"; Anjali's own wrong-size kurta sounds very similar
 * to Priya's. Telling "a similar story" from "a story about Priya" needs judgment.
 *
 * Its answer is checked before anything is cut:
 *  1. Every phrase must appear in the text, character for character (no invented quotes).
 *  2. EVERY phrase must contain one of HER distinguishing details (Indore, Sharma, 7731...).
 *     "came in the wrong size" alone is not evidence that it's Priya: such a phrase is dropped, and a
 *     verdict left with no phrase is a NO. (Until Day 9, ONE anchored phrase was enough, and it could
 *     carry an unanchored one, like a piece of Anjali's line, along with it.)
 *  3. The phrases together may not cover more than 60% of a text that holds someone's own words.
 *     The judge can't wipe out most of Rahul's message: that goes to a human instead.
 *     Text a machine wrote (a memory note, a summary line) may be cut whole: nobody's words are lost.
 *
 * Day 9 adds a second kind of question, the FOLLOW-UP: "this memory note was made from a message
 * that described her as '...'; does the note still carry that?" Same guardrails, easier question.
 * Both use the repeatable model call (temperature 0, fixed seed): the same input, the same verdict.
 *
 * A follow-up also gets a deterministic second opinion, because a 7B model can read "cousin in Indore
 * with wrong size blue kurta" as "about Rahul's cousin, so not about the customer" and say no.
 * If the text visibly CARRIES the confirmed description over (one of her details from it, plus most
 * of its other words, close together), that stretch is cut even when the model said no. Two
 * independent signals agree: the passports say the text was made from a copy where she was confirmed,
 * and the words say the description is still in it.
 */
public class ParaphraseJudge {

    /** The most of someone's own words a confirmed phrase may cover. */
    static final double MAX_COVERAGE = 0.6;
    /** Machine-written text (memory notes, summary lines) may be cut completely. */
    static final double MACHINE_COVERAGE = 1.0;
    static final int MIN_SPAN = 4;
    static final int MAX_SPAN = 300;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "refersToCustomer", Map.of("type", "boolean"),
                    "spans", Map.of("type", "array", "items", Map.of("type", "string")),
                    "reason", Map.of("type", "string")),
            "required", List.of("refersToCustomer", "spans", "reason"));

    static final String SYSTEM = """
            You help erase ONE customer's personal data. You get FACTS about that customer and an EXCERPT
            from some other text. Decide whether the excerpt talks about THIS customer, even indirectly,
            for example "the lady from Indore with the blue kurta". A different customer who had a similar
            problem is NOT this customer. If it does talk about this customer, copy each exact phrase from
            the excerpt that describes them, character for character. Each phrase must include the detail
            that gives them away (a name, place, order number or other fact from FACTS), and nothing else.
            Answer only with JSON: "refersToCustomer" (true or false), "spans" (list of exact phrases,
            empty if false) and "reason" (one short sentence).""";

    static final String FOLLOW_UP_SYSTEM = """
            You help erase ONE person's personal data: the person the FACTS are about. Other customers
            sometimes mention her, for example as their cousin, friend or neighbour, so she can appear
            inside a note that is about someone else. You get the FACTS, a DESCRIPTION of her that was
            already found in another text, and a TEXT that a machine made from that other text (a memory
            note, a log line, a summary). Does the TEXT still mention her through that description, or
            through any fact from FACTS, even reworded, shortened, or as someone else's relative?
            If it does, copy each exact phrase from the TEXT that mentions her, character for character,
            including the detail that gives her away (a name, place, order number or other fact from FACTS).
            Answer only with JSON: "refersToCustomer" (true or false), "spans" (list of exact phrases,
            empty if false) and "reason" (one short sentence).""";

    /** Reason prefix of a follow-up decided by the words carrying over, not by the model. */
    static final String CARRIED_OVER = "Carried over word for word: ";
    /** Small words that say nothing about who someone is. */
    private static final Set<String> GLUE = Set.of("the", "and", "who", "got", "with", "for", "from", "was", "were",
            "has", "had", "have", "her", "his", "she", "him", "that", "this", "about", "into", "she's", "lady", "man",
            "woman", "said", "one", "also");
    private static final Pattern CONTENT_WORD = Pattern.compile("[\\p{L}\\d]{3,}");

    private final ChatModel chat;

    public ParaphraseJudge(ChatModel chat) {
        this.chat = chat;
    }

    /** First look: is this excerpt (picked by meaning search) about her? */
    public Verdict judge(Profile profile, String excerpt, String fullText, double maxCoverage) {
        String user = facts(profile) + "\n\nEXCERPT:\n\"\"\"\n" + excerpt + "\n\"\"\"";
        return check(ask(SYSTEM, user), profile, fullText, maxCoverage, false);
    }

    /** Second look at a copy MADE FROM a copy where she was confirmed, with what was found there as a hint. */
    public Verdict followUp(Profile profile, String text, String fullText, List<String> description,
                            double maxCoverage) {
        String user = facts(profile)
                + "\n\nDESCRIPTION already found in the text this was made from:\n- \""
                + String.join("\"\n- \"", description) + "\""
                + "\n\nTEXT:\n\"\"\"\n" + text + "\n\"\"\"";
        Verdict judged = check(ask(FOLLOW_UP_SYSTEM, user), profile, fullText, maxCoverage, true);
        if (judged.confirmed()) {
            return judged;
        }
        List<String> carried = withoutOverlaps(description.stream()
                .map(d -> carriedOver(d, text, profile))
                .flatMap(Optional::stream)
                .filter(fullText::contains)
                .toList());
        if (carried.isEmpty() || covered(fullText, carried) > maxCoverage * fullText.length()) {
            return judged;
        }
        return new Verdict(true, carried, CARRIED_OVER + String.join(" | ", carried) + " (the model said: "
                + (judged.reason().isBlank() ? "no" : judged.reason()) + ")", null, true);
    }

    /**
     * The stretch of text that carries a confirmed description over, if it visibly does:
     *   - at least one of HER details from the description is in the text (e.g. "Indore"), and
     *   - at least 60% of the description's content words are in the text (whole words, any case), and
     *   - they sit close together (the stretch is at most twice as long as the description).
     * "the lady in Indore who got the wrong size of the blue kurta" vs "cousin in Indore with wrong size
     * blue kurta": Indore, wrong, size, blue, kurta = 5 of 5 content words -> "Indore with wrong size blue kurta".
     */
    static Optional<String> carriedOver(String description, String text, Profile profile) {
        List<String> words = new ArrayList<>();
        Matcher m = CONTENT_WORD.matcher(description);
        while (m.find()) {
            String w = m.group().toLowerCase(Locale.ROOT);
            if (!GLUE.contains(w) && !words.contains(w)) {
                words.add(w);
            }
        }
        if (words.size() < 2) {
            return Optional.empty();
        }
        int start = Integer.MAX_VALUE;
        int end = -1;
        int found = 0;
        boolean anchor = false;
        for (String w : words) {
            Matcher hit = Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(w) + "(?![\\p{L}\\d])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
            if (hit.find()) {
                found++;
                start = Math.min(start, hit.start());
                end = Math.max(end, hit.end());
                anchor |= profile.anchors().stream().anyMatch(a -> a.equalsIgnoreCase(w));
            }
        }
        if (!anchor || found < Math.ceil(0.6 * words.size()) || end - start > 2 * description.length()) {
            return Optional.empty();
        }
        return Optional.of(text.substring(start, end));
    }

    private static String facts(Profile profile) {
        return "FACTS about the customer:\n- " + String.join("\n- ", profile.facts());
    }

    private Map<?, ?> ask(String system, String user) {
        String raw = chat.chatJsonRepeatable(List.of(Message.system(system), Message.user(user)), SCHEMA);
        try {
            return JSON.readValue(raw, Map.class);
        } catch (RuntimeException e) {
            // Temporal retries the step; a judge that keeps answering junk ends in BLOCKED.
            throw new IllegalStateException("The judge did not answer in JSON", e);
        }
    }

    /** The guardrails: whatever the model said, only checked phrases survive. */
    static Verdict check(Map<?, ?> parsed, Profile profile, String fullText, double maxCoverage, boolean followUp) {
        String reason = parsed.get("reason") == null ? "" : String.valueOf(parsed.get("reason"));
        if (!Boolean.TRUE.equals(parsed.get("refersToCustomer"))) {
            return new Verdict(false, List.of(), reason, null, followUp);
        }
        List<String> exact = validSpans(parsed.get("spans"), fullText);
        if (exact.isEmpty()) {
            return new Verdict(true, List.of(), reason, "no exact phrase from the text", followUp);
        }
        List<String> spans = withoutOverlaps(exact.stream().filter(span -> containsAnchor(span, profile)).toList());
        if (spans.isEmpty()) {
            return new Verdict(false, List.of(), reason, "none of the phrases contains a detail of hers", followUp);
        }
        if (covered(fullText, spans) > maxCoverage * fullText.length()) {
            return new Verdict(true, List.of(), reason, "the phrases would cover most of the text", followUp);
        }
        return new Verdict(true, spans, reason, null, followUp);
    }

    /**
     * Longest first; a phrase inside a longer one (any case) is dropped, since they are cut together anyway.
     * "My cousin, the lady in Indore..." and "the lady in Indore..." are ONE quote, not two.
     */
    static List<String> withoutOverlaps(Collection<String> spans) {
        List<String> longestFirst = spans.stream().distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        List<String> kept = new ArrayList<>();
        for (String span : longestFirst) {
            String lower = span.toLowerCase(Locale.ROOT);
            if (kept.stream().noneMatch(k -> k.toLowerCase(Locale.ROOT).contains(lower))) {
                kept.add(span);
            }
        }
        return kept;
    }

    /**
     * How many characters of the text the phrases cover, each character counted ONCE (until the second
     * Day 9 run, overlapping quotes were added up and looked like they covered more than they did).
     */
    static int covered(String text, Collection<String> spans) {
        boolean[] hit = new boolean[text.length()];
        String lower = text.toLowerCase(Locale.ROOT);
        for (String span : spans) {
            String s = span.toLowerCase(Locale.ROOT);
            if (s.isEmpty()) {
                continue;
            }
            for (int at = lower.indexOf(s); at >= 0; at = lower.indexOf(s, at + 1)) {
                Arrays.fill(hit, at, Math.min(text.length(), at + s.length()), true);
            }
        }
        int n = 0;
        for (boolean b : hit) {
            n += b ? 1 : 0;
        }
        return n;
    }

    /** Only phrases that really are in the text, of a sensible length. */
    static List<String> validSpans(Object spans, String fullText) {
        List<String> out = new ArrayList<>();
        if (!(spans instanceof List<?> list)) {
            return out;
        }
        String haystack = fullText.toLowerCase(Locale.ROOT);
        for (Object item : list) {
            String span = String.valueOf(item).trim();
            if (span.length() >= MIN_SPAN && span.length() <= MAX_SPAN
                    && haystack.contains(span.toLowerCase(Locale.ROOT)) && !out.contains(span)) {
                out.add(span);
            }
        }
        return out;
    }

    static boolean containsAnchor(String span, Profile profile) {
        for (String anchor : profile.anchors()) {
            Pattern word = Pattern.compile("(?<![\\p{L}\\d])" + Pattern.quote(anchor) + "(?![\\p{L}\\d])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            if (word.matcher(span).find()) {
                return true;
            }
        }
        return false;
    }
}
