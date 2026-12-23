package com.forgetops.ai;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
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
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(timeout);   // the first call loads the model into memory, which is slow
        this.http = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
        this.chatModel = chatModel;
        this.embedModel = embedModel;
    }

    /** A little randomness for the company's everyday answers... */
    private static final Map<String, Object> EVERYDAY = Map.of("temperature", 0.2, "num_predict", 400);
    /** ...and none at all when a result must be reproducible: always pick the likeliest word. */
    private static final Map<String, Object> REPEATABLE = Map.of("temperature", 0, "seed", 42, "num_predict", 400);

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

    @SuppressWarnings("unchecked")
    private String call(List<Message> messages, Map<String, Object> format, Map<String, Object> options) {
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
        Map<String, Object> response = http.post().uri("/api/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);
        if (response == null || !(response.get("message") instanceof Map<?, ?> message)) {
            throw new IllegalStateException("Ollama returned no message");
        }
        Object content = message.get("content");
        return content == null ? "" : content.toString().trim();
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] embed(String text) {
        Map<String, Object> response = http.post().uri("/api/embed")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", embedModel, "input", text))
                .retrieve()
                .body(Map.class);
        if (response == null || !(response.get("embeddings") instanceof List<?> embeddings) || embeddings.isEmpty()) {
            throw new IllegalStateException("Ollama returned no embedding (is '" + embedModel + "' pulled?)");
        }
        List<Number> values = (List<Number>) embeddings.getFirst();
        float[] vector = new float[values.size()];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = values.get(i).floatValue();
        }
        return vector;
    }
}
