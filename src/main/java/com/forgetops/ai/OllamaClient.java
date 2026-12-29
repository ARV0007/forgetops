package com.forgetops.ai;

import com.forgetops.common.Http;
import com.forgetops.telemetry.Attr;
import com.forgetops.telemetry.Spans;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Talks to the Ollama server running on your Mac (http://localhost:11434).
 *  POST /api/chat   answers (optionally forced into a JSON schema with "format")
 *  POST /api/embed  embeddings
 * No SDK: two plain HTTP calls are easier to understand and to swap for Gemini later.
 */
public class OllamaClient implements ChatModel, EmbeddingModel {

    private final RestClient http;
    private final String chatModel;
    private final String embedModel;

    public OllamaClient(String baseUrl, String chatModel, String embedModel, Duration timeout) {
        // The time limit is generous: the first call loads the model into memory, which is slow.
        this.http = Http.client(baseUrl, timeout, r -> true).build();
        this.chatModel = chatModel;
        this.embedModel = embedModel;
    }

    /** A little randomness for the company's everyday answers... */
    private static final Map<String, Object> EVERYDAY = Map.of("temperature", 0.2, "num_predict", 400);
    /** ...and none at all when a result must be reproducible: always pick the likeliest word. */
    private static final Map<String, Object> REPEATABLE = Map.of("temperature", 0, "seed", 42, "num_predict", 400);
    /**
     * Day 11 (CAG): repeatable, with an explicit 8K context. If a prompt is longer than the context window,
     * Ollama silently drops its BEGINNING, which is exactly where the rulebook is. So the window is set
     * on purpose, never left to the default.
     */
    static final Map<String, Object> GROUNDED = Map.of("temperature", 0, "seed", 42, "num_predict", 600, "num_ctx", 8192);

    @Override
    public String chat(List<Message> messages) {
        return call(messages, null, EVERYDAY);
    }

    @Override
    public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
        return call(messages, jsonSchema, EVERYDAY);
    }

    @Override
    public String chatRepeatable(List<Message> messages) {
        return call(messages, null, REPEATABLE);
    }

    @Override
    public String chatJsonRepeatable(List<Message> messages, Map<String, Object> jsonSchema) {
        return call(messages, jsonSchema, REPEATABLE);
    }

    @Override
    public String modelName() {
        return chatModel;
    }

    /**
     * The rulebook prefix is identical on every call, so Ollama can reuse its cached computation for it and
     * only read the new part. keep_alive keeps the model (and that cache) in memory between questions.
     */
    @Override
    public Completion chatJsonGrounded(List<Message> messages, Map<String, Object> jsonSchema) {
        Map<String, Object> response = request(messages, jsonSchema, GROUNDED, "30m");
        return new Completion(text(response), intOf(response.get("prompt_eval_count")),
                intOf(response.get("prompt_eval_cached_count")),
                nanosToMillis(response.get("prompt_eval_duration")), nanosToMillis(response.get("total_duration")));
    }

    private static int intOf(Object v) {
        return v instanceof Number n ? n.intValue() : -1;
    }

    private static long nanosToMillis(Object v) {
        return v instanceof Number n ? n.longValue() / 1_000_000 : -1;
    }

    private String call(List<Message> messages, Map<String, Object> format, Map<String, Object> options) {
        return text(request(messages, format, options, null));
    }

    private static String text(Map<String, Object> response) {
        if (!(response.get("message") instanceof Map<?, ?> message)) {
            throw new IllegalStateException("Ollama returned no message");
        }
        Object content = message.get("content");
        return content == null ? "" : content.toString().trim();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> request(List<Message> messages, Map<String, Object> format, Map<String, Object> options,
                                        String keepAlive) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", chatModel);
        body.put("stream", false);
        body.put("messages", messages.stream()
                .map(m -> Map.of("role", m.role(), "content", m.content()))
                .toList());
        body.put("options", options);
        if (format != null) {
            body.put("format", format);
        }
        if (keepAlive != null) {
            body.put("keep_alive", keepAlive);
        }
        return Spans.calling("chat", now -> {
            now.put(Attr.AI_PROVIDER, "ollama").put(Attr.AI_OPERATION, "chat").put(Attr.AI_MODEL, chatModel);
            Spans.debug(messages.getLast().content());              // does nothing, unless the chaos switch is on
            Map<String, Object> response = http.post().uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            if (response == null) {
                throw new IllegalStateException("Ollama returned no message");
            }
            now.put(Attr.AI_INPUT_TOKENS, intOf(response.get("prompt_eval_count")))
                    .put(Attr.AI_OUTPUT_TOKENS, intOf(response.get("eval_count")));
            return response;
        });
    }

    @Override
    public float[] embed(String text) {
        return embedAll(List.of(text)).getFirst();
    }

    /** /api/embed takes a list: one trip for many sentences, and the model works on them together. */
    @Override
    @SuppressWarnings("unchecked")
    public List<float[]> embedAll(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }
        Map<String, Object> response = Spans.calling("embeddings", now -> {
            now.put(Attr.AI_PROVIDER, "ollama").put(Attr.AI_OPERATION, "embeddings").put(Attr.AI_MODEL, embedModel);
            Spans.debug(texts.getFirst());
            return (Map<String, Object>) http.post().uri("/api/embed")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("model", embedModel, "input", texts))
                    .retrieve()
                    .body(Map.class);
        });
        if (response == null || !(response.get("embeddings") instanceof List<?> embeddings) || embeddings.size() != texts.size()) {
            throw new IllegalStateException("Ollama did not return one embedding per text (is '" + embedModel + "' pulled?)");
        }
        return ((List<List<Number>>) embeddings).stream().map(OllamaClient::toVector).toList();
    }

    private static float[] toVector(List<Number> values) {
        float[] vector = new float[values.size()];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = values.get(i).floatValue();
        }
        return vector;
    }
}
