package com.forgetops.counsel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Day 11: the rulebook Counsel explains its decisions from (policy/rulebook.md).
 *
 * Each section is "## ID | Title", a "Source:" line and a short plain-language text. It is small on purpose:
 * the WHOLE rulebook goes into the model's context on every question (cache-augmented generation, CAG),
 * instead of retrieving pieces of it (RAG). Nothing can be missed by a retriever, and because the text never
 * changes between questions, the model can reuse its cached reading of it.
 */
public record Rulebook(String version, String sha256, Map<String, Section> sections) {

    public record Section(String id, String title, String source, String text) {
    }

    private static final Pattern HEADING = Pattern.compile("^## ([A-Z0-9][A-Z0-9-]{1,40}) \\| (.+)$");
    private static final Pattern VERSION = Pattern.compile("^version: (\\S+)$");

    /** Strict, like the policy: a malformed rulebook stops the app instead of explaining from half of it. */
    public static Rulebook parse(String markdown) {
        String version = null;
        Map<String, Section> sections = new LinkedHashMap<>();
        String id = null;
        String title = null;
        String source = null;
        List<String> body = new ArrayList<>();
        for (String raw : (markdown + "\n## END-OF-FILE | end").split("\n")) {
            String line = raw.stripTrailing();
            Matcher v = VERSION.matcher(line);
            if (version == null && v.matches()) {
                version = v.group(1);
                continue;
            }
            Matcher h = HEADING.matcher(line);
            if (h.matches() || line.startsWith("## ")) {
                if (!h.matches()) {
                    throw new IllegalStateException("Rulebook heading must look like '## ID | Title': " + line);
                }
                if (id != null) {
                    String text = String.join(" ", body).trim();
                    if (source == null || text.isEmpty()) {
                        throw new IllegalStateException("Rulebook section " + id + " needs a Source: line and a text");
                    }
                    if (sections.put(id, new Section(id, title, source, text)) != null) {
                        throw new IllegalStateException("Two rulebook sections are called " + id);
                    }
                }
                id = h.group(1);
                title = h.group(2).trim();
                source = null;
                body.clear();
                continue;
            }
            if (id == null) {
                continue;                       // the preamble before the first section
            }
            if (line.startsWith("Source: ") && source == null) {
                source = line.substring("Source: ".length()).trim();
            } else if (!line.isBlank()) {
                body.add(line.trim());
            }
        }
        if (version == null) {
            throw new IllegalStateException("The rulebook needs a 'version:' line");
        }
        if (sections.isEmpty()) {
            throw new IllegalStateException("The rulebook has no sections");
        }
        return new Rulebook(version, sha256(markdown), Map.copyOf(sections));
    }

    /** The exact text given to the model: same order, same bytes, every time (so its cache can be reused). */
    public String asPrompt() {
        StringBuilder sb = new StringBuilder();
        sections.values().stream().sorted(java.util.Comparator.comparing(Section::id)).forEach(s -> sb
                .append('[').append(s.id()).append("] ").append(s.title()).append(" (").append(s.source()).append(")\n")
                .append(s.text()).append("\n\n"));
        return sb.toString().stripTrailing();
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
