package com.forgetops.tracer;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.tracer.TracerModel.Profile;
import com.forgetops.tracer.TracerModel.Verdict;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The LLM decides whether an excerpt talks about this person, even without her name.
 * Embeddings can only say "this sounds similar"; Anjali's own wrong-size kurta sounds very similar
 * to Priya's. Telling "a similar story" from "a story about Priya" needs judgment.
 *
 * Its answer is checked before anything is cut:
 *  1. Every phrase must appear in the text, character for character (no invented quotes).
 *  2. At least one phrase must contain one of HER distinguishing details (Indore, Sharma, 7731...).
 *     "came in the wrong size" alone is not evidence that it's Priya: that's a NO.
 *  3. The phrases together may not cover more than 60% of the text. The judge can't wipe out
 *     most of Rahul's message: that goes to a human instead.
 */
public class ParaphraseJudge {

    static final double MAX_COVERAGE = 0.6;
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

    private final ChatModel chat;

    public ParaphraseJudge(ChatModel chat) {
        this.chat = chat;
    }

    public Verdict judge(Profile profile, String excerpt, String fullText) {
        String user = "FACTS about the customer:\n- " + String.join("\n- ", profile.facts())
                + "\n\nEXCERPT:\n\"\"\"\n" + excerpt + "\n\"\"\"";
        String raw = chat.chatJson(List.of(Message.system(SYSTEM), Message.user(user)), SCHEMA);
        Map<?, ?> parsed;
        try {
            parsed = JSON.readValue(raw, Map.class);
        } catch (RuntimeException e) {
            // Temporal retries the step; a judge that keeps answering junk ends in BLOCKED.
            throw new IllegalStateException("The judge did not answer in JSON", e);
        }
        String reason = parsed.get("reason") == null ? "" : String.valueOf(parsed.get("reason"));
        if (!Boolean.TRUE.equals(parsed.get("refersToCustomer"))) {
            return new Verdict(false, List.of(), reason, null);
        }
        List<String> spans = validSpans(parsed.get("spans"), fullText);
        if (spans.isEmpty()) {
            return new Verdict(true, List.of(), reason, "no exact phrase from the text");
        }
        if (spans.stream().noneMatch(span -> containsAnchor(span, profile))) {
            return new Verdict(false, List.of(), reason, "none of the phrases contains a detail of hers");
        }
        int covered = spans.stream().mapToInt(String::length).sum();
        if (covered > MAX_COVERAGE * fullText.length()) {
            return new Verdict(true, List.of(), reason, "the phrases would cover most of the text");
        }
        return new Verdict(true, spans, reason, null);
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
