package com.forgetops.telemetry;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Day 18: everything a trace may say, and what each value must look like. There is no "other": a field that
 * isn't here can't be written, and PrivacyGuard removes it if somebody finds another way.
 *
 * Text values have narrow patterns on purpose. "SHRED_KEY" fits forgetops.step; "Priya, +91 98765 43210"
 * fits nothing.
 */
public enum Attr {

    SUBJECT("forgetops.subject_id", "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"),    // a random id
    STEP("forgetops.step", "[A-Z_]{1,40}"),
    OUTCOME("forgetops.outcome", "[A-Z_]{1,40}"),
    WAITED_FOR("forgetops.waited_for", "[A-Z_]{1,40}"),
    KIND("forgetops.kind", "[A-Z_]{1,40}"),
    SURFACE("forgetops.surface", "[a-z-]{1,40}"),
    ATTEMPT("forgetops.attempt"),
    ROUND("forgetops.round"),
    COPIES("forgetops.copies"),
    FOUND("forgetops.found"),
    SCORE("forgetops.score"),
    HTTP_METHOD("http.request.method", "GET|POST|PUT|DELETE"),
    HTTP_ROUTE("http.route", "/[a-z0-9/{}._-]{0,120}"),
    HTTP_STATUS("http.response.status_code"),
    AI_PROVIDER("gen_ai.provider.name", "[a-z]{1,20}"),
    AI_OPERATION("gen_ai.operation.name", "chat|embeddings"),
    AI_MODEL("gen_ai.request.model", "[A-Za-z0-9][A-Za-z0-9._:-]{0,60}"),
    AI_INPUT_TOKENS("gen_ai.usage.input_tokens"),
    AI_OUTPUT_TOKENS("gen_ai.usage.output_tokens"),
    ERROR_TYPE("error.type", "[A-Za-z][A-Za-z0-9_$]{0,80}");                       // the class name, never the message

    private static final Map<String, Attr> BY_KEY = Arrays.stream(values())
            .collect(Collectors.toMap(Attr::key, Function.identity()));

    private final String key;
    private final Pattern pattern;      // null: a number

    Attr(String key) {
        this.key = key;
        this.pattern = null;
    }

    Attr(String key, String pattern) {
        this.key = key;
        this.pattern = Pattern.compile(pattern);
    }

    public String key() {
        return key;
    }

    boolean allows(Object value) {
        return pattern == null ? value instanceof Long : value instanceof String s && pattern.matcher(s).matches();
    }

    static boolean allowed(String key, Object value) {
        Attr a = BY_KEY.get(key);
        return a != null && a.allows(value);
    }
}
