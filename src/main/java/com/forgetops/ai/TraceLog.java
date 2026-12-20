package com.forgetops.ai;

import com.forgetops.ai.ChatModel.Message;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Every LLM call written to a JSON-lines file, prompt and answer in full.
 * This is what real teams do for debugging, and it's exactly why logs end up full
 * of personal data. Forgetting someone here means editing text files (REDACT).
 */
public class TraceLog {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Path file;

    public TraceLog(Path file) {
        this.file = file;
    }

    /** Appends one trace line and returns its id. */
    public synchronized String write(String kind, String model, List<Message> prompt, String response) {
        String traceId = UUID.randomUUID().toString();
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("traceId", traceId);
        line.put("at", Instant.now().toString());
        line.put("kind", kind);
        line.put("model", model);
        line.put("prompt", prompt);
        line.put("response", response);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, JSON.writeValueAsString(line) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write trace to " + file, e);
        }
        return traceId;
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
}
