package com.forgetops.company;

import com.forgetops.common.SqlArrays;
import com.forgetops.company.CompanyModel.CachedAnswer;
import com.forgetops.company.CompanyModel.ChatMessage;
import com.forgetops.company.CompanyModel.Invoice;
import com.forgetops.company.CompanyModel.MarketingContact;
import com.forgetops.company.CompanyModel.MemoryFact;
import com.forgetops.company.CompanyModel.Summary;
import com.forgetops.surgeon.CopyConnector.Echo;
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

    /** Day 19: other customers who typed this phrase themselves, inside a message or as the whole message. */
    public Echo echo(String phrase, String customerRef) {
        return jdbc.sql("""
                        select count(distinct customer_ref) as inside,
                               count(distinct customer_ref) filter (where lower(btrim(content)) = lower(btrim(:phrase))) as whole
                        from company_chat_message
                        where role = 'customer' and customer_ref <> :ref and position(lower(:phrase) in lower(content)) > 0
                        """)
                .param("phrase", phrase).param("ref", customerRef)
                .query((rs, n) -> new Echo(rs.getInt("inside"), rs.getInt("whole"))).single();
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
        out.put("invoices", count("company_invoice"));
        out.put("marketingContacts", count("company_marketing_contact"));
        out.put("suppressions", count("company_marketing_suppression"));
        out.put("trainingRows", count("company_training_example"));
        return out;
    }

    // ---- Day 10: billing ----

    private static final RowMapper<Invoice> INVOICE = (rs, n) -> new Invoice(
            rs.getObject("id", UUID.class), rs.getString("customer_ref"), rs.getString("order_ref"),
            rs.getString("billing_name"), rs.getLong("amount_paise"), rs.getDate("issued_on").toLocalDate(),
            SqlArrays.uuids(rs.getArray("passport_ids")), rs.getTimestamp("created_at").toInstant());

    public void insertInvoice(Invoice i) {
        jdbc.sql("""
                        insert into company_invoice (id, customer_ref, order_ref, billing_name, amount_paise, issued_on, passport_ids)
                        values (:id, :ref, :order, :name, :amount, :issued, cast(:pids as uuid[]))
                        """)
                .param("id", i.id()).param("ref", i.customerRef()).param("order", i.orderRef())
                .param("name", i.billingName()).param("amount", i.amountPaise())
                .param("issued", java.sql.Date.valueOf(i.issuedOn()))
                .param("pids", SqlArrays.uuidLiteralOrEmpty(i.passportIds()))
                .update();
    }

    public List<Invoice> findInvoices(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select * from company_invoice where id in (:ids) order by created_at, id")
                .param("ids", ids).query(INVOICE).list();
    }

    public List<Invoice> allInvoices() {
        return jdbc.sql("select * from company_invoice order by created_at, id").query(INVOICE).list();
    }

    public int deleteInvoices(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("delete from company_invoice where id in (:ids)").param("ids", ids).update();
    }

    // ---- Day 10: marketing ----

    private static final RowMapper<MarketingContact> CONTACT = (rs, n) -> new MarketingContact(
            rs.getObject("id", UUID.class), rs.getString("customer_ref"), rs.getString("channel"),
            rs.getString("contact"), rs.getString("segment"), SqlArrays.uuids(rs.getArray("passport_ids")),
            rs.getTimestamp("created_at").toInstant());

    public void insertMarketingContact(MarketingContact c) {
        jdbc.sql("""
                        insert into company_marketing_contact (id, customer_ref, channel, contact, segment, passport_ids)
                        values (:id, :ref, :channel, :contact, :segment, cast(:pids as uuid[]))
                        """)
                .param("id", c.id()).param("ref", c.customerRef()).param("channel", c.channel())
                .param("contact", c.contact()).param("segment", c.segment())
                .param("pids", SqlArrays.uuidLiteralOrEmpty(c.passportIds()))
                .update();
    }

    public List<MarketingContact> findMarketingContacts(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select * from company_marketing_contact where id in (:ids) order by created_at, id")
                .param("ids", ids).query(CONTACT).list();
    }

    public List<MarketingContact> allMarketingContacts() {
        return jdbc.sql("select * from company_marketing_contact order by created_at, id").query(CONTACT).list();
    }

    public List<MarketingContact> contactsInSegment(String segment) {
        return jdbc.sql("select * from company_marketing_contact where segment = :s order by created_at, id")
                .param("s", segment).query(CONTACT).list();
    }

    public int deleteMarketingContacts(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("delete from company_marketing_contact where id in (:ids)").param("ids", ids).update();
    }

    /** Idempotent: suppressing twice is the same as once. */
    public void addSuppression(String fingerprint, String channel) {
        jdbc.sql("insert into company_marketing_suppression (fingerprint, channel) values (:f, :c) on conflict do nothing")
                .param("f", fingerprint).param("c", channel).update();
    }

    public boolean isSuppressed(String fingerprint) {
        return jdbc.sql("select count(*) from company_marketing_suppression where fingerprint = :f")
                .param("f", fingerprint).query(Long.class).single() > 0;
    }

    private long count(String table) {
        // table names come from the fixed list above, never from user input
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }
}
