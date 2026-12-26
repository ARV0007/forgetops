package com.forgetops.events;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** Day 17: which events were already applied, and which never can be. */
@Repository
public class InboxRepository {

    /** Where a message sits in Kafka. */
    public record Position(String topic, int partition, long offset) {
    }

    public record DeadLetter(UUID id, UUID subjectId, String reason, int partition, long offset, String receivedAt,
                             String resolvedBy) {
    }

    public record Counts(long applied, long late, long deadLetters) {
    }

    private final JdbcClient jdbc;

    public InboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** true exactly once per event id, in the same transaction as the passport it leads to. */
    public boolean claim(LineageEvent e, Position at, boolean late) {
        return jdbc.sql("""
                        insert into lineage_inbox (event_id, type, subject_id, late, kafka_partition, kafka_offset)
                        values (:id, :type, :sid, :late, :p, :o) on conflict (event_id) do nothing
                        """)
                .param("id", e.eventId()).param("type", e.type().name()).param("sid", e.subjectId()).param("late", late)
                .param("p", at.partition()).param("o", at.offset()).update() == 1;
    }

    /** The message itself is not kept (it could hold anything), only where it is. Safe to call twice. */
    public void bury(Position at, UUID subjectId, String reason) {
        jdbc.sql("""
                        insert into lineage_dead_letter (id, topic, kafka_partition, kafka_offset, subject_id, reason)
                        values (:id, :t, :p, :o, :sid, :why) on conflict (topic, kafka_partition, kafka_offset) do nothing
                        """)
                .param("id", UUID.randomUUID()).param("t", at.topic()).param("p", at.partition()).param("o", at.offset())
                .param("sid", subjectId).param("why", reason).update();
    }

    /** Unresolved ones first; newest first. */
    public List<DeadLetter> deadLetters() {
        return jdbc.sql("select * from lineage_dead_letter order by resolved_by is not null, received_at desc limit 200")
                .query((rs, n) -> new DeadLetter(rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class),
                        rs.getString("reason"), rs.getInt("kafka_partition"), rs.getLong("kafka_offset"),
                        rs.getTimestamp("received_at").toInstant().toString(), rs.getString("resolved_by"))).list();
    }

    /** Unresolved messages about her, or about we don't know whom. */
    public long unresolvedFor(UUID subjectId) {
        return jdbc.sql("select count(*) from lineage_dead_letter where resolved_by is null and (subject_id = :sid or subject_id is null)")
                .param("sid", subjectId).query(Long.class).single();
    }

    public boolean resolve(UUID id, String by) {
        return jdbc.sql("update lineage_dead_letter set resolved_by = :by, resolved_at = now() where id = :id and resolved_by is null")
                .param("by", by).param("id", id).update() == 1;
    }

    public Counts counts() {
        return jdbc.sql("""
                        select (select count(*) from lineage_inbox) as applied,
                               (select count(*) from lineage_inbox where late) as late,
                               (select count(*) from lineage_dead_letter where resolved_by is null) as dead
                        """).query((rs, n) -> new Counts(rs.getLong("applied"), rs.getLong("late"), rs.getLong("dead"))).single();
    }
}
