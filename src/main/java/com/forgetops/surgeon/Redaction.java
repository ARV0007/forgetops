package com.forgetops.surgeon;

import java.util.Collection;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Cuts exact strings ("needles") out of text. Case doesn't matter, and the longest needle wins:
 * "12 MG Road, Indore" is replaced as a whole before "Indore" alone gets a chance.
 * Running it twice changes nothing the second time, which keeps the erasers idempotent.
 */
public final class Redaction {

    /** What a removed detail is replaced with. */
    public static final String MARK = "[forgotten]";

    private Redaction() {
    }

    public static String redact(String text, Collection<String> needles) {
        Pattern pattern = pattern(needles);
        if (text == null || pattern == null) {
            return text;
        }
        return pattern.matcher(text).replaceAll(Matcher.quoteReplacement(MARK));
    }

    public static boolean containsAny(String text, Collection<String> needles) {
        Pattern pattern = pattern(needles);
        return text != null && pattern != null && pattern.matcher(text).find();
    }

    /** null when there is nothing to look for (an empty pattern would match everywhere). */
    private static Pattern pattern(Collection<String> needles) {
        String alternatives = needles.stream()
                .filter(n -> n != null && !n.isBlank())
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        if (alternatives.isEmpty()) {
            return null;
        }
        return Pattern.compile(alternatives, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
