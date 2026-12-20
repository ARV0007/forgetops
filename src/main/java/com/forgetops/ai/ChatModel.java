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

    String modelName();
}
