package com.forgetops.ai;

import java.util.List;
import java.util.Map;

/** Anything that can answer a conversation. Ollama today; Gemini for the cloud later. */
public interface ChatModel {

    record Message(String role, String content) {
        public static Message system(String content) {
            return new Message("system", content);
        }

        public static Message user(String content) {
            return new Message("user", content);
        }
    }

    /** Free-text answer. */
    String chat(List<Message> messages);

    /** Answer that must match the given JSON schema (structured output). Returns the raw JSON text. */
    String chatJson(List<Message> messages, Map<String, Object> jsonSchema);

    /**
     * Like {@link #chat}, but repeatable: temperature 0 and a fixed seed, so the same prompt gives the
     * same answer on the same machine. Golden questions and the Tracer's judge use this, so a result
     * can be reproduced later ("why did it cut this?"). Test fakes are repeatable already.
     */
    default String chatRepeatable(List<Message> messages) {
        return chat(messages);
    }

    /** Like {@link #chatJson}, but repeatable (see {@link #chatRepeatable}). */
    default String chatJsonRepeatable(List<Message> messages, Map<String, Object> jsonSchema) {
        return chatJson(messages, jsonSchema);
    }

    /**
     * Day 11: an answer plus what it cost. promptTokensRead is how many prompt tokens the model actually
     * had to read for this call: with a cached prefix (CAG), it drops to roughly the length of the new
     * part. -1 means "not reported" (fakes, other providers).
     */
    record Completion(String text, int promptTokensRead, long promptMillis, long totalMillis) {
    }

    /**
     * Day 11: repeatable JSON with a context window big enough for a whole rulebook in the prompt
     * (cache-augmented generation), returning usage numbers. Default: no numbers.
     */
    default Completion chatJsonGrounded(List<Message> messages, Map<String, Object> jsonSchema) {
        return new Completion(chatJsonRepeatable(messages, jsonSchema), -1, -1, -1);
    }

    String modelName();
}
