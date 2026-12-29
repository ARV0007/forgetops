package com.forgetops.ai;

import com.forgetops.ai.ChatModel.Message;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Every LLM call written to a JSON-lines file, prompt and answer in full.
 * This is what real teams do for debugging, and it's exactly why logs end up full
 * of personal data. Forgetting someone here means editing text files (REDACT).
 */
public class TraceLog {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;

    /**
     * Day 19: one parsed line. A thousand erasures read this file several thousand times; parsing all of its JSON
     * each time was slow, and everyone waited for it in one queue. The lines are kept here as long as the file is
     * exactly the one we last saw (size and time), so a change made by hand is noticed.
     */
    private record Line(String id, String customer, String json, String text) {
    }

    private List<Line> lines = new ArrayList<>();
    private String seen = "";

    public TraceLog(Path file) {
        this.file = file;
    }

    /** Appends one trace line and returns its id. */
    public synchronized String write(String kind, String model, List<Message> prompt, String response) {
        return write(kind, model, null, prompt, response);
    }

    /**
     * customer = whose conversation this call was part of (Day 9). A log line from Priya's conversation
     * is HERS, even when other customers' chunks were retrieved into its prompt: erasing her deletes it.
     * null for calls that mix customers on purpose, like the daily summary.
     */
    public synchronized String write(String kind, String model, String customer, List<Message> prompt, String response) {
        String traceId = UUID.randomUUID().toString();
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("traceId", traceId);
        line.put("at", Instant.now().toString());
        line.put("kind", kind);
        if (customer != null) {
            line.put("customer", customer);
        }
        line.put("model", model);
        line.put("prompt", prompt);
        line.put("response", response);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            ownerOnly(file);
            String json = JSON.writeValueAsString(line);
            lines();                              // up to date before we add to it
            Files.writeString(file, json + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            lines.add(line(json));
            seen = fingerprint();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write trace to " + file, e);
        }
        return traceId;
    }

    // ---- Day 6: what the erasure connector needs ----

    /** All text inside these trace lines (every string value, joined), by trace id. */
    public synchronized Map<String, String> texts(Collection<String> traceIds) {
        return texts(traceIds::contains);
    }

    /** All text of every line, by trace id (for the Cartographer's full scan). */
    public synchronized Map<String, String> allTexts() {
        return texts(id -> true);
    }

    private Map<String, String> texts(java.util.function.Predicate<String> wanted) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Line line : lines()) {
            if (wanted.test(line.id())) {
                out.put(line.id(), line.text());
            }
        }
        return out;
    }

    /** Whose conversation each of these lines belongs to (lines without a customer are left out). */
    public synchronized Map<String, String> customers(Collection<String> traceIds) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Line line : lines()) {
            if (line.customer() != null && traceIds.contains(line.id())) {
                out.put(line.id(), line.customer());
            }
        }
        return out;
    }

    /** Removes these lines from the file. Returns how many were removed now. */
    public synchronized int delete(Collection<String> traceIds) {
        return rewrite(traceIds, parsed -> null);
    }

    /** Rewrites every string inside these lines through the redactor. Returns lines that changed. */
    public synchronized int redact(Collection<String> traceIds, UnaryOperator<String> redactor) {
        return rewrite(traceIds, parsed -> {
            Object changed = mapStrings(parsed, redactor);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) changed;
            return map;
        });
    }

    /**
     * A log file can't be edited in place, so: write a new version next to it, then swap it in with
     * one atomic rename. A crash half-way leaves either the old file or the new one, never half of each.
     */
    private int rewrite(Collection<String> traceIds, UnaryOperator<Map<String, Object>> change) {
        if (!Files.exists(file)) {
            return 0;
        }
        List<Line> kept = new ArrayList<>();
        int changed = 0;
        for (Line line : lines()) {
            if (!traceIds.contains(line.id())) {
                kept.add(line);
                continue;
            }
            Map<String, Object> parsed = parse(line.json());
            Map<String, Object> replaced = change.apply(parsed);
            if (replaced == null) {
                changed++;
                continue;
            }
            Line now = line(JSON.writeValueAsString(replaced));
            if (!now.json().equals(JSON.writeValueAsString(parsed))) {
                changed++;
            }
            kept.add(now);
        }
        if (changed == 0) {
            return 0;
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".rewrite");
        try {
            StringBuilder content = new StringBuilder();
            kept.forEach(l -> content.append(l.json()).append('\n'));
            Files.deleteIfExists(tmp);
            ownerOnly(tmp);
            Files.writeString(tmp, content.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not rewrite " + file, e);
        }
        lines = kept;
        seen = fingerprint();
        return changed;
    }

    /** The file's lines, parsed; read again only if the file is not the one we last saw. */
    private List<Line> lines() {
        String now = fingerprint();
        if (!now.equals(seen)) {
            try {
                lines = new ArrayList<>();
                if (!now.isEmpty()) {
                    Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(l -> !l.isBlank())
                            .map(TraceLog::line).forEach(lines::add);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            seen = now;
        }
        return lines;
    }

    private static Line line(String json) {
        Map<String, Object> parsed = parse(json);
        StringBuilder text = new StringBuilder();
        collectStrings(parsed, text);
        Object customer = parsed.get("customer");
        return new Line(String.valueOf(parsed.get("traceId")), customer == null ? null : customer.toString(), json, text.toString());
    }

    private String fingerprint() {
        try {
            return Files.exists(file) ? Files.size(file) + " " + Files.getLastModifiedTime(file) + " "
                    + Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class).fileKey() : "";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String line) {
        return JSON.readValue(line, LinkedHashMap.class);
    }

    private static Object mapStrings(Object value, UnaryOperator<String> f) {
        if (value instanceof String s) {
            return f.apply(s);
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(k, mapStrings(v, f)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            list.forEach(v -> out.add(mapStrings(v, f)));
            return out;
        }
        return value;
    }

    private static void collectStrings(Object value, StringBuilder out) {
        if (value instanceof String s) {
            out.append(s).append('\n');
        } else if (value instanceof Map<?, ?> map) {
            map.values().forEach(v -> collectStrings(v, out));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> collectStrings(v, out));
        }
    }

    public long countLines() {
        if (!Files.exists(file)) {
            return 0;
        }
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            return lines.filter(l -> !l.isBlank()).count();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Path file() {
        return file;
    }

    /**
     * Day S: prompt logs hold personal data, so the file is created readable by its owner only (rw-------)
     * where the file system supports it. An existing file is left as it is.
     */
    static void ownerOnly(Path path) throws IOException {
        if (Files.exists(path) || !path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        Files.createFile(path, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
    }
}
