package com.forgetops.company;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Day 17: announcements the shop has written down but maybe not sent yet. */
@Repository
public class OutboxRepository {

    private static final long RELAY_LOCK = 0x6f7574626f78L;

    public record Entry(long id, String key, String payload) {
    }

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Must run in the same transaction as the change it announces. */
    public void add(UUID eventId, String key, String payload) {
        jdbc.sql("insert into company_outbox (event_id, message_key, payload) values (:id, :key, :payload)")
                .param("id", eventId).param("key", key).param("payload", payload).update();
    }

    /** One relay at a time: two would send in a mixed-up order. Released with the transaction. */
    public void lock() {
        jdbc.sql("select pg_advisory_xact_lock(:id)").param("id", RELAY_LOCK).query((rs, n) -> 0).list();
    }

    public List<Entry> unsent(int max) {
        return jdbc.sql("select id, message_key, payload from company_outbox where sent_at is null order by id limit :max")
                .param("max", max).query((rs, n) -> new Entry(rs.getLong("id"), rs.getString("message_key"), rs.getString("payload"))).list();
    }

    public void markSent(Collection<Long> ids) {
        if (!ids.isEmpty()) {
            jdbc.sql("update company_outbox set sent_at = now() where id in (:ids)").param("ids", ids).update();
        }
    }

    public long pending() {
        return jdbc.sql("select count(*) from company_outbox where sent_at is null").query(Long.class).single();
    }
}
