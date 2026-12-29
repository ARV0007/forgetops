package com.forgetops.testsupport;

import com.forgetops.ai.ChatModel;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.company.CompanyModel.CachedAnswer;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Invoice;
import com.forgetops.company.CompanyModel.MarketingContact;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.company.CompanyRepository;
import com.forgetops.vector.VectorStore;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

        /**
         * "Extracts" facts with simple rules so tests know exactly what to expect. For the daily summary
         * (a schema with "lines") it writes one line per "- [customer] message" line: "customer: message".
         */
        @Override
        public String chatJson(List<Message> messages, Map<String, Object> jsonSchema) {
            String text = messages.getLast().content();
            if (jsonSchema.get("properties") instanceof Map<?, ?> props && props.containsKey("lines")) {
                prompts.add(messages);
                List<Map<String, String>> lines = new ArrayList<>();
                for (String line : text.split("\n")) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^- \\[([^\\]]+)\\] (.*)$").matcher(line);
                    if (m.matches()) {
                        lines.add(Map.of("customer", m.group(1), "text", m.group(1) + ": " + m.group(2)));
                    }
                }
                return JSON.writeValueAsString(Map.of("lines", lines));
            }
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

        /**
         * Repeatable, like temperature 0: the answer depends only on the prompt. It repeats the notes the
         * customer-history assistant was given, so golden questions can check facts in it.
         */
        @Override
        public String chatRepeatable(List<Message> messages) {
            String system = messages.getFirst().content();
            int notes = system.indexOf("Notes about the customer:");
            String body = notes < 0 ? system : system.substring(notes + "Notes about the customer:".length());
            return "From the notes: " + body.replaceAll("\\s*\\n-?\\s*", " ").trim();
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

    /**
     * Behaves like Qdrant, including its ghosts: delete() hides points from every API call
     * but keeps them in {@link #ghosts}, just as Qdrant keeps them on disk. purge() removes both,
     * and also deletes the snapshots taken before it.
     */
    public static class InMemoryVectorStore implements VectorStore {

        private record Point(float[] vector, Map<String, Object> payload) {
        }

        private final Map<String, Map<UUID, Point>> collections = new HashMap<>();
        private final Map<String, Map<UUID, Point>> ghosts = new HashMap<>();
        private final Map<String, Map<String, Set<UUID>>> snapshots = new HashMap<>();
        private int version = 1;
        private int snapshotCounter = 0;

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
        public List<Hit> scroll(String collection, int limit) {
            return collections.getOrDefault(collection, Map.of()).entrySet().stream()
                    .map(e -> new Hit(e.getKey(), 1.0, e.getValue().payload()))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<Hit> retrieve(String collection, Collection<UUID> ids) {
            Map<UUID, Point> points = collections.getOrDefault(collection, Map.of());
            return ids.stream().filter(points::containsKey)
                    .map(id -> new Hit(id, 1.0, points.get(id).payload()))
                    .toList();
        }

        @Override
        public long count(String collection) {
            return collections.getOrDefault(collection, Map.of()).size();
        }

        @Override
        public void delete(String collection, Collection<UUID> ids) {
            Map<UUID, Point> points = collections.getOrDefault(collection, new HashMap<>());
            Map<UUID, Point> ghost = ghosts.computeIfAbsent(collection, c -> new HashMap<>());
            for (UUID id : ids) {
                Point p = points.remove(id);
                if (p != null) {
                    ghost.put(id, p);
                }
            }
        }

        /** Like Qdrant's rebuild: removed points AND the old versions of repaired points leave no ghost. */
        @Override
        public PurgeReport purge(String collection, Collection<UUID> ids, Map<UUID, Replacement> repair) {
            delete(collection, ids);
            delete(collection, repair.keySet());
            ghosts.remove(collection);
            long copied = count(collection);
            repair.forEach((id, r) -> collections.get(collection).put(id, new Point(r.vector(), r.payload())));
            String old = collection + "__v" + version;
            version++;
            List<String> deleted = new ArrayList<>(listSnapshots(collection));
            snapshots.remove(collection);
            String replacement = deleted.isEmpty() ? null : snapshot(collection);
            return new PurgeReport(collection, old, collection + "__v" + version, ids.size() + repair.size(),
                    copied, repair.size(), deleted, replacement);
        }

        /** The vector stored for a point (tests check that a repaired point was embedded again). */
        public float[] vectorOf(String collection, UUID id) {
            Point p = collections.getOrDefault(collection, Map.of()).get(id);
            return p == null ? null : p.vector();
        }

        @Override
        public String snapshot(String collection) {
            String name = collection + "-snapshot-" + (++snapshotCounter);
            snapshots.computeIfAbsent(collection, c -> new LinkedHashMap<>())
                    .put(name, Set.copyOf(collections.getOrDefault(collection, Map.of()).keySet()));
            return name;
        }

        @Override
        public List<String> listSnapshots(String collection) {
            return List.copyOf(snapshots.getOrDefault(collection, Map.of()).keySet());
        }

        /** What a forensic copy of the disk would still reveal after a soft delete. */
        public Set<UUID> ghosts(String collection) {
            return ghosts.getOrDefault(collection, Map.of()).keySet();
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
        public com.forgetops.surgeon.CopyConnector.Echo echo(String phrase, String customerRef) {
            String p = phrase.trim().toLowerCase(Locale.ROOT);
            List<ChatMessage> others = messages.stream().filter(m -> m.role().equals("customer") && !m.customerRef().equals(customerRef)
                    && m.content().toLowerCase(Locale.ROOT).contains(p)).toList();
            return new com.forgetops.surgeon.CopyConnector.Echo((int) others.stream().map(ChatMessage::customerRef).distinct().count(),
                    (int) others.stream().filter(m -> m.content().trim().toLowerCase(Locale.ROOT).equals(p)).map(ChatMessage::customerRef).distinct().count());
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

        // ---- Day 6: erasure connector support ----

        @Override
        public Map<UUID, String> messageCustomers(Collection<UUID> ids) {
            Map<UUID, String> out = new LinkedHashMap<>();
            messages.stream().filter(m -> ids.contains(m.id())).forEach(m -> out.put(m.id(), m.customerRef()));
            return out;
        }

        @Override
        public Map<UUID, String> messageContents(Collection<UUID> ids) {
            Map<UUID, String> out = new LinkedHashMap<>();
            messages.stream().filter(m -> ids.contains(m.id())).forEach(m -> out.put(m.id(), m.content()));
            return out;
        }

        @Override
        public int deleteMessages(Collection<UUID> ids) {
            int before = messages.size();
            messages.removeIf(m -> ids.contains(m.id()));
            return before - messages.size();
        }

        @Override
        public void updateMessageContent(UUID id, String content) {
            messages.replaceAll(m -> m.id().equals(id)
                    ? new ChatMessage(m.id(), m.conversationId(), m.customerRef(), m.role(), content, m.passportIds(), m.createdAt())
                    : m);
        }

        @Override
        public Map<UUID, String> facts(Collection<UUID> ids) {
            Map<UUID, String> out = new LinkedHashMap<>();
            memory.stream().filter(f -> ids.contains(f.id())).forEach(f -> out.put(f.id(), f.fact()));
            return out;
        }

        @Override
        public int deleteFacts(Collection<UUID> ids) {
            int before = memory.size();
            memory.removeIf(f -> ids.contains(f.id()));
            return before - memory.size();
        }

        @Override
        public void updateFact(UUID id, String fact) {
            memory.replaceAll(f -> f.id().equals(id)
                    ? new MemoryFact(f.id(), f.customerRef(), fact, f.passportIds(), f.createdAt())
                    : f);
        }

        @Override
        public Map<String, String> cacheTexts(Collection<String> keys) {
            Map<String, String> out = new LinkedHashMap<>();
            cache.forEach((k, c) -> {
                if (keys.contains(k)) {
                    out.put(k, c.question() + "\n" + c.answer());
                }
            });
            return out;
        }

        @Override
        public int deleteCache(Collection<String> keys) {
            int before = cache.size();
            cache.keySet().removeIf(keys::contains);
            return before - cache.size();
        }

        @Override
        public Map<UUID, String> allMessageContents() {
            Map<UUID, String> out = new LinkedHashMap<>();
            messages.forEach(m -> out.put(m.id(), m.content()));
            return out;
        }

        @Override
        public Map<UUID, String> allFacts() {
            Map<UUID, String> out = new LinkedHashMap<>();
            memory.forEach(f -> out.put(f.id(), f.fact()));
            return out;
        }

        @Override
        public Map<String, String> allCacheTexts() {
            return cacheTexts(cache.keySet());
        }

        @Override
        public Map<UUID, String> allSummaryContents() {
            Map<UUID, String> out = new LinkedHashMap<>();
            summaries.forEach(x -> out.put(x.id(), x.content()));
            return out;
        }

        public int cacheSize() {
            return cache.size();
        }

        public Set<String> cacheKeys() {
            return Set.copyOf(cache.keySet());
        }

        @Override
        public Optional<Summary> findSummary(UUID id) {
            return summaries.stream().filter(x -> x.id().equals(id)).findFirst();
        }

        @Override
        public void updateSummary(UUID id, String content, List<String> lineOwners) {
            summaries.replaceAll(x -> x.id().equals(id)
                    ? new Summary(x.id(), x.period(), content, List.copyOf(lineOwners), x.passportIds(), x.createdAt())
                    : x);
        }

        @Override
        public List<ChatMessage> findConversation(String customerRef) {
            return messages.stream().filter(m -> m.customerRef().equals(customerRef)).toList();
        }

        @Override
        public int deleteSummary(UUID id) {
            int before = summaries.size();
            summaries.removeIf(x -> x.id().equals(id));
            return before - summaries.size();
        }

        @Override
        public Map<String, Long> counts() {
            return Map.of("chatMessages", (long) messages.size(), "memoryFacts", (long) memory.size(),
                    "summaries", (long) summaries.size(), "cachedAnswers", (long) cache.size(),
                    "invoices", (long) invoices.size(), "marketingContacts", (long) contacts.size(),
                    "suppressions", (long) suppressed.size());
        }

        // ---- Day 10: billing and marketing

        public final List<Invoice> invoices = new ArrayList<>();
        public final List<MarketingContact> contacts = new ArrayList<>();
        public final Map<String, String> suppressed = new LinkedHashMap<>();

        @Override
        public void insertInvoice(Invoice i) {
            invoices.add(new Invoice(i.id(), i.customerRef(), i.orderRef(), i.billingName(), i.amountPaise(),
                    i.issuedOn(), i.passportIds(), Instant.now()));
        }

        @Override
        public List<Invoice> findInvoices(Collection<UUID> ids) {
            return invoices.stream().filter(i -> ids.contains(i.id())).toList();
        }

        @Override
        public List<Invoice> allInvoices() {
            return List.copyOf(invoices);
        }

        @Override
        public int deleteInvoices(Collection<UUID> ids) {
            int before = invoices.size();
            invoices.removeIf(i -> ids.contains(i.id()));
            return before - invoices.size();
        }

        @Override
        public void insertMarketingContact(MarketingContact c) {
            contacts.add(new MarketingContact(c.id(), c.customerRef(), c.channel(), c.contact(), c.segment(),
                    c.passportIds(), Instant.now()));
        }

        @Override
        public List<MarketingContact> findMarketingContacts(Collection<UUID> ids) {
            return contacts.stream().filter(c -> ids.contains(c.id())).toList();
        }

        @Override
        public List<MarketingContact> allMarketingContacts() {
            return List.copyOf(contacts);
        }

        @Override
        public List<MarketingContact> contactsInSegment(String segment) {
            return contacts.stream().filter(c -> c.segment().equals(segment)).toList();
        }

        @Override
        public int deleteMarketingContacts(Collection<UUID> ids) {
            int before = contacts.size();
            contacts.removeIf(c -> ids.contains(c.id()));
            return before - contacts.size();
        }

        @Override
        public void addSuppression(String fingerprint, String channel) {
            suppressed.putIfAbsent(fingerprint, channel);
        }

        @Override
        public boolean isSuppressed(String fingerprint) {
            return suppressed.containsKey(fingerprint);
        }
    }
}
