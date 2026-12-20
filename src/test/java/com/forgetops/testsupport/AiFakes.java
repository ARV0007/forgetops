package com.forgetops.testsupport;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.company.CompanyModel.CachedAnswer;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.company.CompanyRepository;
import com.forgetops.vector.VectorStore;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Stand-ins for Ollama, Qdrant and the company tables, so the agent can be tested in milliseconds. */
public final class AiFakes {

    private AiFakes() {
    }

    /** Answers predictably and remembers every prompt it was given. */
    public static class FakeChatModel implements ChatModel {

        private static final JsonMapper JSON = JsonMapper.builder().build();
        public final List<List<Message>> prompts = new ArrayList<>();

        @Override
        public String chat(List<Message> messages) {
            prompts.add(messages);
            return "Thanks for reaching out! We are on it (answer #" + prompts.size() + ").";
        }

        /** "Extracts" facts with two simple rules so tests know exactly what to expect. */
        @Override
        public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
            String text = messages.getLast().content();
            List<String> facts = new ArrayList<>();
            if (text.contains("evening")) {
                facts.add("Prefers calls in the evening");
            }
            if (text.contains("Indore")) {
                facts.add("Lives in Indore");
            }
            if (text.contains("Pune")) {
                facts.add("Lives in Pune");
            }
            return JSON.writeValueAsString(Map.of("facts", facts));
        }

        @Override
        public String modelName() {
            return "fake-chat";
        }

        public String lastSystemPrompt() {
            return prompts.getLast().getFirst().content();
        }
    }

    /** Bag-of-words hashing: texts that share words end up close together. */
    public static class FakeEmbeddingModel implements EmbeddingModel {

        @Override
        public float[] embed(String text) {
            float[] v = new float[64];
            for (String word : text.toLowerCase(Locale.ROOT).split("\\W+")) {
                if (!word.isBlank()) {
                    v[Math.floorMod(word.hashCode(), 64)] += 1f;
                }
            }
            double norm = 0;
            for (float x : v) {
                norm += x * x;
            }
            norm = Math.sqrt(norm);
            if (norm > 0) {
                for (int i = 0; i < v.length; i++) {
                    v[i] /= (float) norm;
                }
            }
            return v;
        }

        @Override
        public String modelName() {
            return "fake-embed";
        }
    }

    public static class InMemoryVectorStore implements VectorStore {

        private record Point(float[] vector, Map<String, Object> payload) {
        }

        private final Map<String, Map<UUID, Point>> collections = new HashMap<>();

        @Override
        public void ensureCollection(String collection, int dimension) {
            collections.computeIfAbsent(collection, c -> new LinkedHashMap<>());
        }

        @Override
        public void upsert(String collection, UUID id, float[] vector, Map<String, Object> payload) {
            collections.get(collection).put(id, new Point(vector, payload));
        }

        @Override
        public List<Hit> search(String collection, float[] vector, int limit) {
            Map<UUID, Point> points = collections.getOrDefault(collection, Map.of());
            return points.entrySet().stream()
                    .map(e -> new Hit(e.getKey(), cosine(vector, e.getValue().vector()), e.getValue().payload()))
                    .sorted(Comparator.comparingDouble(Hit::score).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<Hit> findByPayload(String collection, String key, String value, int limit) {
            return collections.getOrDefault(collection, Map.of()).entrySet().stream()
                    .filter(e -> value.equals(String.valueOf(e.getValue().payload().get(key))))
                    .map(e -> new Hit(e.getKey(), 1.0, e.getValue().payload()))
                    .limit(limit)
                    .toList();
        }

        @Override
        public long count(String collection) {
            return collections.getOrDefault(collection, Map.of()).size();
        }

        private static double cosine(float[] a, float[] b) {
            double dot = 0;
            for (int i = 0; i < a.length; i++) {
                dot += a[i] * b[i];
            }
            return dot;   // both are already normalised
        }
    }

    public static class FakeCompanyRepository extends CompanyRepository {

        public final List<ChatMessage> messages = new ArrayList<>();
        public final List<MemoryFact> memory = new ArrayList<>();
        public final List<Summary> summaries = new ArrayList<>();
        private final Map<String, CachedAnswer> cache = new LinkedHashMap<>();

        public FakeCompanyRepository() {
            super(null);
        }

        @Override
        public void insertMessage(ChatMessage m) {
            messages.add(new ChatMessage(m.id(), m.conversationId(), m.customerRef(), m.role(), m.content(),
                    m.passportIds(), Instant.now()));
        }

        @Override
        public List<ChatMessage> findCustomerMessages() {
            return messages.stream().filter(m -> m.role().equals("customer")).toList();
        }

        @Override
        public void insertMemory(MemoryFact f) {
            memory.add(f);
        }

        @Override
        public List<MemoryFact> findMemory(String customerRef) {
            return memory.stream().filter(f -> f.customerRef().equals(customerRef)).toList();
        }

        @Override
        public void insertSummary(Summary s) {
            summaries.add(s);
        }

        @Override
        public Optional<CachedAnswer> findCache(String questionKey) {
            return Optional.ofNullable(cache.get(questionKey));
        }

        @Override
        public void putCache(CachedAnswer c) {
            cache.putIfAbsent(c.questionKey(), c);
        }

        @Override
        public Map<String, Long> counts() {
            return Map.of("chatMessages", (long) messages.size(), "memoryFacts", (long) memory.size(),
                    "summaries", (long) summaries.size(), "cachedAnswers", (long) cache.size());
        }
    }
}
