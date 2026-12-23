package com.forgetops.company;

import com.forgetops.common.SqlArrays;
import com.forgetops.company.CompanyModel.CachedAnswer;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.company.CompanyModel.Summary;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class CompanyRepository {

    private static final RowMapper<ChatMessage> MESSAGE = (rs, n) -> new ChatMessage(
            rs.getObject("id", UUID.class), rs.getString("conversation_id"), rs.getString("customer_ref"),
            rs.getString("role"), rs.getString("content"), SqlArrays.uuids(rs.getArray("passport_ids")),
            rs.getTimestamp("created_at").toInstant());

    private static final RowMapper<MemoryFact> MEMORY = (rs, n) -> new MemoryFact(
            rs.getObject("id", UUID.class), rs.getString("customer_ref"), rs.getString("fact"),
            SqlArrays.uuids(rs.getArray("passport_ids")), rs.getTimestamp("created_at").toInstant());

    private static final RowMapper<CachedAnswer> CACHE = (rs, n) -> new CachedAnswer(
            rs.getString("question_key"), rs.getString("question"), rs.getString("answer"),
            SqlArrays.uuids(rs.getArray("passport_ids")), rs.getTimestamp("created_at").toInstant());

    private static final RowMapper<Summary> SUMMARY = (rs, n) -> new Summary(
            rs.getObject("id", UUID.class), rs.getString("period"), rs.getString("content"),
            SqlArrays.texts(rs.getArray("line_owners")), SqlArrays.uuids(rs.getArray("passport_ids")),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcClient jdbc;

    public CompanyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertMessage(ChatMessage m) {
        jdbc.sql("""
                        insert into company_chat_message (id, conversation_id, customer_ref, role, content, passport_ids)
                        values (:id, :conv, :ref, :role, :content, cast(:pids as uuid[]))
                        """)
                .param("id", m.id()).param("conv", m.conversationId()).param("ref", m.customerRef())
                .param("role", m.role()).param("content", m.content())
                .param("pids", SqlArrays.uuidLiteralOrEmpty(m.passportIds()))
                .update();
    }

    public List<ChatMessage> findCustomerMessages() {
        return jdbc.sql("select * from company_chat_message where role = 'customer' order by created_at")
                .query(MESSAGE).list();
    }

    public void insertMemory(MemoryFact f) {
        jdbc.sql("""
                        insert into company_agent_memory (id, customer_ref, fact, passport_ids)
                        values (:id, :ref, :fact, cast(:pids as uuid[]))
                        """)
                .param("id", f.id()).param("ref", f.customerRef()).param("fact", f.fact())
                .param("pids", SqlArrays.uuidLiteralOrEmpty(f.passportIds()))
                .update();
    }

    public List<MemoryFact> findMemory(String customerRef) {
        return jdbc.sql("select * from company_agent_memory where customer_ref = :ref order by created_at, id")
                .param("ref", customerRef).query(MEMORY).list();
    }

    public void insertSummary(Summary s) {
        jdbc.sql("""
                        insert into company_summary (id, period, content, line_owners, passport_ids)
                        values (:id, :period, :content, cast(:owners as text[]), cast(:pids as uuid[]))
                        """)
                .param("id", s.id()).param("period", s.period()).param("content", s.content())
                .param("owners", SqlArrays.textLiteral(s.lineOwners()))
                .param("pids", SqlArrays.uuidLiteralOrEmpty(s.passportIds()))
                .update();
    }

    /** Day 9: a surgical edit keeps the row (same id, same passports for everyone else). */
    public void updateSummary(UUID id, String content, List<String> lineOwners) {
        jdbc.sql("update company_summary set content = :c, line_owners = cast(:owners as text[]) where id = :id")
                .param("c", content).param("owners", SqlArrays.textLiteral(lineOwners)).param("id", id)
                .update();
    }

    /** Day 9: one customer's whole conversation (their messages and the agent's replies), oldest first. */
    public List<ChatMessage> findConversation(String customerRef) {
        return jdbc.sql("select * from company_chat_message where customer_ref = :ref order by created_at, id")
                .param("ref", customerRef).query(MESSAGE).list();
    }

    public Optional<CachedAnswer> findCache(String questionKey) {
        return jdbc.sql("select * from company_answer_cache where question_key = :k")
                .param("k", questionKey).query(CACHE).optional();
    }

    public void putCache(CachedAnswer c) {
        jdbc.sql("""
                        insert into company_answer_cache (question_key, question, answer, passport_ids)
                        values (:k, :q, :a, cast(:pids as uuid[]))
                        on conflict (question_key) do nothing
                        """)
                .param("k", c.questionKey()).param("q", c.question()).param("a", c.answer())
                .param("pids", SqlArrays.uuidLiteralOrEmpty(c.passportIds()))
                .update();
    }

    // ---- Day 6: what the erasure connectors need (read / delete / rewrite single rows) ----

    /** Whose conversation each message is in (Day 9: her own conversation is hers, whatever was retrieved into it). */
    public Map<UUID, String> messageCustomers(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return toMap(jdbc.sql("select id, customer_ref from company_chat_message where id in (:ids)")
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("customer_ref"))).list());
    }

    public Map<UUID, String> messageContents(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return toMap(jdbc.sql("select id, content from company_chat_message where id in (:ids)")
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("content"))).list());
    }

    public int deleteMessages(Collection<UUID> ids) {
        return ids.isEmpty() ? 0 : jdbc.sql("delete from company_chat_message where id in (:ids)")
                .param("ids", ids).update();
    }

    public void updateMessageContent(UUID id, String content) {
        jdbc.sql("update company_chat_message set content = :c where id = :id")
                .param("c", content).param("id", id).update();
    }

    public Map<UUID, String> facts(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return toMap(jdbc.sql("select id, fact from company_agent_memory where id in (:ids)")
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("fact"))).list());
    }

    public int deleteFacts(Collection<UUID> ids) {
        return ids.isEmpty() ? 0 : jdbc.sql("delete from company_agent_memory where id in (:ids)")
                .param("ids", ids).update();
    }

    public void updateFact(UUID id, String fact) {
        jdbc.sql("update company_agent_memory set fact = :f where id = :id")
                .param("f", fact).param("id", id).update();
    }

    /** question + newline + answer, by question key */
    public Map<String, String> cacheTexts(Collection<String> keys) {
        if (keys.isEmpty()) {
            return Map.of();
        }
        return toMap(jdbc.sql("select question_key, question, answer from company_answer_cache where question_key in (:keys)")
                .param("keys", keys)
                .query((rs, n) -> Map.entry(rs.getString("question_key"),
                        rs.getString("question") + "\n" + rs.getString("answer"))).list());
    }

    public int deleteCache(Collection<String> keys) {
        return keys.isEmpty() ? 0 : jdbc.sql("delete from company_answer_cache where question_key in (:keys)")
                .param("keys", keys).update();
    }

    public Optional<Summary> findSummary(UUID id) {
        return jdbc.sql("select * from company_summary where id = :id")
                .param("id", id).query(SUMMARY).optional();
    }

    public int deleteSummary(UUID id) {
        return jdbc.sql("delete from company_summary where id = :id").param("id", id).update();
    }

    // ---- Day 7: full scans for the Cartographer ----

    public Map<UUID, String> allMessageContents() {
        return toMap(jdbc.sql("select id, content from company_chat_message")
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("content"))).list());
    }

    public Map<UUID, String> allFacts() {
        return toMap(jdbc.sql("select id, fact from company_agent_memory")
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("fact"))).list());
    }

    public Map<String, String> allCacheTexts() {
        return toMap(jdbc.sql("select question_key, question, answer from company_answer_cache")
                .query((rs, n) -> Map.entry(rs.getString("question_key"),
                        rs.getString("question") + "\n" + rs.getString("answer"))).list());
    }

    public Map<UUID, String> allSummaryContents() {
        return toMap(jdbc.sql("select id, content from company_summary")
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("content"))).list());
    }

    private static <K> Map<K, String> toMap(List<Map.Entry<K, String>> entries) {
        Map<K, String> out = new LinkedHashMap<>();
        entries.forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("chatMessages", count("company_chat_message"));
        out.put("memoryFacts", count("company_agent_memory"));
        out.put("summaries", count("company_summary"));
        out.put("cachedAnswers", count("company_answer_cache"));
        return out;
    }

    private long count(String table) {
        // table names come from the fixed list above, never from user input
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }
}
