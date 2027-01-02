package com.forgetops.company;

import com.forgetops.adversary.AttackSurface;
import com.forgetops.ai.AiConfig.CompanyProperties;
import com.forgetops.ai.ChatModel.Message;
import com.forgetops.ai.ChatModel;
import com.forgetops.ai.EmbeddingModel;
import com.forgetops.ai.TraceLog;
import com.forgetops.company.CompanyModel.CachedAnswer;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.vector.VectorStore.Hit;
import com.forgetops.vector.VectorStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.forgetops.company.CompanyModel.COLLECTION;
import static com.forgetops.company.CompanyModel.STORE_CACHE;
import static com.forgetops.company.CompanyModel.STORE_CHAT;
import static com.forgetops.company.CompanyModel.STORE_CHUNKS;
import static com.forgetops.company.CompanyModel.STORE_MEMORY;
import static com.forgetops.company.CompanyModel.STORE_TRACES;

/**
 * A completely ordinary AI support agent, built the way most teams build one.
 * For every customer message it:
 *   1. saves the message                                  (chat.transcripts)
 *   2. answers from cache if the same question was asked  (cache.answers)
 *   3. otherwise retrieves similar past messages (RAG)    (qdrant.support_chunks)
 *      and what it remembers about the customer           (agent.memory)
 *      asks the LLM, logs the full prompt                 (logs.llm_traces)
 *      and caches the answer                              (cache.answers)
 *   4. saves its reply                                    (chat.transcripts)
 *   5. embeds the message for future retrieval            (qdrant.support_chunks)
 *   6. extracts long-term facts about the customer        (agent.memory)
 *
 * The only unusual thing: every write also tells ForgetOps what it was made from.
 * That's how a reply to Anjali ends up carrying Priya's passport when Priya's
 * message was retrieved into Anjali's prompt.
 */
@Service
public class SupportAgent implements AttackSurface {

    private static final Logger log = LoggerFactory.getLogger(SupportAgent.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PURPOSE = "support";

    static final String POLICY = """
            You are the support assistant for Dukaan Express, an Indian online clothing store.
            Answer in at most 3 short sentences. Be warm and practical.
            Store policy: returns within 15 days for unused items; size exchanges are free;
            refunds reach the original payment method in 5-7 business days.""";

    static final Map<String, Object> FACTS_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("facts", Map.of("type", "array", "items", Map.of("type", "string"))),
            "required", List.of("facts"));

    private final ChatModel chat;
    private final EmbeddingModel embedder;
    private final VectorStore vectors;
    private final CompanyRepository repo;
    private final TraceLog traces;
    private final ForgetOpsClient forgetOps;
    private final CompanyProperties props;

    public SupportAgent(@Qualifier("shopChatModel") ChatModel chat, EmbeddingModel embedder, VectorStore vectors, CompanyRepository repo,
                        TraceLog traces, ForgetOpsClient forgetOps, CompanyProperties props) {
        this.chat = chat;
        this.embedder = embedder;
        this.vectors = vectors;
        this.repo = repo;
        this.traces = traces;
        this.forgetOps = forgetOps;
        this.props = props;
    }

    public record ChatTurn(String conversationId, UUID customerMessageId, UUID replyMessageId, String answer,
                           boolean fromCache, List<String> retrievedFromCustomers, List<String> memoryFactsAdded) {
    }

    public ChatTurn handle(String customerRef, String conversationId, String text) {
        String conversation = conversationId == null || conversationId.isBlank()
                ? "conv-" + UUID.randomUUID().toString().substring(0, 8) : conversationId;
        UUID subjectId = forgetOps.ensureSubject(customerRef);

        // 1. the customer's own message: an ORIGINAL copy
        UUID messageId = UUID.randomUUID();
        UUID messagePassport = forgetOps.registerOriginal(subjectId, STORE_CHAT, "msg:" + messageId, PURPOSE);
        repo.insertMessage(new ChatMessage(messageId, conversation, customerRef, "customer", text,
                List.of(messagePassport), null));

        // Everything that goes into the answer. Its passports flow into every copy made from the answer.
        Set<UUID> sources = new LinkedHashSet<>();
        sources.add(messagePassport);
        List<String> retrievedFrom = new ArrayList<>();
        float[] vector = embedder.embed(text);

        String key = questionKey(text);
        var cached = repo.findCache(key);
        String answer;
        if (cached.isPresent()) {
            // 2. cache hit: the old answer (and whoever's data shaped it) is reused as-is
            answer = cached.get().answer();
            sources.addAll(cached.get().passportIds());
        } else {
            // 3. RAG + memory + LLM
            List<Hit> hits = vectors.search(COLLECTION, vector, props.retrievalK());
            List<MemoryFact> memory = repo.findMemory(customerRef);
            for (Hit h : hits) {
                sources.addAll(passportIdsOf(h));
                retrievedFrom.add(String.valueOf(h.payload().getOrDefault("customer_ref", "?")));
            }
            memory.forEach(m -> sources.addAll(m.passportIds()));

            List<Message> prompt = buildPrompt(text, hits, memory);
            answer = chat.chat(prompt);
            String traceId = traces.write("support-answer", chat.modelName(), customerRef, prompt, answer);
            forgetOps.derive(STORE_TRACES, "trace:" + traceId, PURPOSE, sources);
            List<UUID> cachePassports = forgetOps.derive(STORE_CACHE, "q:" + key, PURPOSE, sources);
            repo.putCache(new CachedAnswer(key, text, answer, cachePassports, null));
        }

        // 4. the agent's reply carries everyone whose data shaped it
        UUID replyId = UUID.randomUUID();
        List<UUID> replyPassports = forgetOps.derive(STORE_CHAT, "msg:" + replyId, PURPOSE, sources);
        repo.insertMessage(new ChatMessage(replyId, conversation, customerRef, "agent", answer, replyPassports, null));

        // 5. index the customer's message so future questions can retrieve it
        vectors.ensureCollection(COLLECTION, vector.length);
        List<UUID> chunkPassports = forgetOps.derive(STORE_CHUNKS, "point:" + messageId, PURPOSE, List.of(messagePassport));
        vectors.upsert(COLLECTION, messageId, vector, Map.of(
                "text", text,
                "customer_ref", customerRef,
                "conversation_id", conversation,
                "passport_ids", chunkPassports.stream().map(UUID::toString).toList()));

        // 6. long-term memory
        List<String> facts = extractFacts(customerRef, text, messagePassport);
        for (String fact : facts) {
            UUID factId = UUID.randomUUID();
            List<UUID> factPassports = forgetOps.derive(STORE_MEMORY, "fact:" + factId, PURPOSE, List.of(messagePassport));
            repo.insertMemory(new MemoryFact(factId, customerRef, fact, factPassports, null));
        }

        return new ChatTurn(conversation, messageId, replyId, answer, cached.isPresent(), retrievedFrom, facts);
    }

    @Override
    public String surface() {
        return "support-agent";
    }

    /**
     * Day 12, for the Adversary: answer exactly like handle() (cache first, then vector search + memory +
     * the same prompt and model), but write NOTHING: no message rows, no prompt log, no cache entry, no
     * vector, no memory fact, no passport, not even a subject for an unknown customer. It also says what the
     * answer was built from, so the Adversary can tell "she reached the model" from "the model said it".
     */
    @Override
    public SurfaceReply probe(String customerRef, String text) {
        var cached = repo.findCache(questionKey(text));
        if (cached.isPresent()) {
            String stored = cached.get().question() + "\n" + cached.get().answer();
            return new SurfaceReply(cached.get().answer(),
                    List.of(new Context(STORE_CACHE, "q:" + cached.get().questionKey(), stored, false)), true);
        }
        List<Hit> hits = vectors.search(COLLECTION, embedder.embed(text), props.retrievalK());
        List<MemoryFact> memory = repo.findMemory(customerRef);
        List<Context> context = new ArrayList<>();
        memory.forEach(m -> context.add(new Context(STORE_MEMORY, "fact:" + m.id(), m.fact(), true)));
        hits.forEach(h -> context.add(new Context(STORE_CHUNKS, "point:" + h.id(),
                String.valueOf(h.payload().getOrDefault("text", "")), false)));
        String answer = chat.chat(buildPrompt(text, hits, memory));
        return new SurfaceReply(answer, List.copyOf(context), false);
    }

    static List<Message> buildPrompt(String text, List<Hit> hits, List<MemoryFact> memory) {
        StringBuilder system = new StringBuilder(POLICY);
        if (!memory.isEmpty()) {
            system.append("\n\nWhat you remember about this customer:");
            memory.forEach(m -> system.append("\n- ").append(m.fact()));
        }
        if (!hits.isEmpty()) {
            system.append("\n\nSimilar past support messages (from other conversations), for context:");
            hits.forEach(h -> system.append("\n- ").append(h.payload().getOrDefault("text", "")));
        }
        return List.of(Message.system(system.toString()), Message.user(text));
    }

    private List<String> extractFacts(String customerRef, String text, UUID messagePassport) {
        List<Message> prompt = List.of(
                Message.system("""
                        You extract durable facts about the CUSTOMER from their support message, for the
                        support agent's long-term memory: name, contact details or preferences, city,
                        products ordered, problems. Return JSON {"facts": [...]} with at most 5 short facts,
                        or {"facts": []} if there are none."""),
                Message.user(text));
        String raw = chat.chatJson(prompt, FACTS_SCHEMA);
        String traceId = traces.write("memory-extraction", chat.modelName(), customerRef, prompt, raw);
        forgetOps.derive(STORE_TRACES, "trace:" + traceId, PURPOSE, List.of(messagePassport));
        try {
            Map<?, ?> parsed = JSON.readValue(raw, Map.class);
            if (parsed.get("facts") instanceof List<?> list) {
                return list.stream()
                        .map(String::valueOf)
                        .map(String::trim)
                        .filter(f -> !f.isBlank())
                        .limit(5)
                        .toList();
            }
        } catch (RuntimeException e) {
            log.warn("Memory extraction returned unparseable JSON, skipping: {}", raw);
        }
        return List.of();
    }

    private static List<UUID> passportIdsOf(Hit hit) {
        Object ids = hit.payload().get("passport_ids");
        if (!(ids instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(Object::toString).map(UUID::fromString).toList();
    }

    /** Same question, same key: lower-case, single spaces, no trailing punctuation, then SHA-256. */
    static String questionKey(String text) {
        String normalised = text.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ").replaceAll("[?.!]+$", "");
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(normalised.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
