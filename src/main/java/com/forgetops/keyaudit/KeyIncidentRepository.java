package com.forgetops.keyaudit;

import com.forgetops.keyaudit.KeyIncident.Kind;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Repository
public class KeyIncidentRepository {

    private final JdbcClient jdbc;

    public KeyIncidentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Opens an incident, unless the same one is already open. Returns whether it is new. */
    public boolean open(Kind kind, UUID subjectId, String note) {
        return jdbc.sql("""
                        insert into key_incident (id, kind, subject_id, note) values (:id, :kind, :subject, :note)
                        on conflict (subject_id, kind) where resolved_at is null do nothing
                        """)
                .param("id", UUID.randomUUID()).param("kind", kind.name()).param("subject", subjectId).param("note", note)
                .update() == 1;
    }

    public int resolve(Kind kind, UUID subjectId) {
        return jdbc.sql("update key_incident set resolved_at = now() where kind = :kind and subject_id = :subject and resolved_at is null")
                .param("kind", kind.name()).param("subject", subjectId).update();
    }

    public List<KeyIncident> latest() {
        return jdbc.sql("select * from key_incident order by found_at desc limit 100").query((rs, n) -> new KeyIncident(
                rs.getObject("id", UUID.class), Kind.valueOf(rs.getString("kind")), rs.getObject("subject_id", UUID.class),
                rs.getTimestamp("found_at").toInstant(), instant(rs.getTimestamp("resolved_at")), rs.getString("note"))).list();
    }

    public List<UUID> openSubjects(Kind kind) {
        return jdbc.sql("select subject_id from key_incident where kind = :kind and resolved_at is null")
                .param("kind", kind.name()).query(UUID.class).list();
    }

    private static java.time.Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
