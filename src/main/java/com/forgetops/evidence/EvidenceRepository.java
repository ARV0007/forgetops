package com.forgetops.evidence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** Rows of tracer_evidence: one encrypted phrase each, plus where it was found (no personal data). */
@Repository
public class EvidenceRepository {

    public record EvidenceRow(UUID id, UUID subjectId, String foundIn, String wrappedDek, byte[] ciphertext) {
    }

    private final JdbcClient jdbc;

    public EvidenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(EvidenceRow row) {
        jdbc.sql("""
                        insert into tracer_evidence (id, subject_id, found_in, wrapped_dek, ciphertext)
                        values (:id, :sid, :foundIn, :dek, :ct)
                        """)
                .param("id", row.id()).param("sid", row.subjectId()).param("foundIn", row.foundIn())
                .param("dek", row.wrappedDek()).param("ct", row.ciphertext())
                .update();
    }

    public List<EvidenceRow> findBySubject(UUID subjectId) {
        return jdbc.sql("select * from tracer_evidence where subject_id = :sid order by created_at, id")
                .param("sid", subjectId)
                .query((rs, n) -> new EvidenceRow(rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class),
                        rs.getString("found_in"), rs.getString("wrapped_dek"), rs.getBytes("ciphertext")))
                .list();
    }
}
