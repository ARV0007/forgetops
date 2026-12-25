package com.forgetops.score;

import com.forgetops.score.ScoreModel.Certificate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Day 13: certificate bodies, stored exactly as hashed. */
@Repository
public class CertificateRepository {

    private final JdbcClient jdbc;

    public CertificateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** False if this erasure run already has one (it is kept, never overwritten). */
    public boolean insert(Certificate c) {
        return jdbc.sql("""
                        insert into erasure_certificate (id, subject_id, workflow_id, run_id, score, grade, body,
                                                         body_sha256, issued_at)
                        values (:id, :sid, :wf, :run, :score, :grade, :body, :sha, :issued)
                        on conflict (run_id) do nothing
                        """)
                .param("id", c.id()).param("sid", c.subjectId()).param("wf", c.workflowId()).param("run", c.runId())
                .param("score", c.score()).param("grade", c.grade()).param("body", c.body()).param("sha", c.bodySha256())
                .param("issued", Timestamp.from(Instant.parse(c.issuedAt())))
                .update() == 1;
    }

    public Optional<Certificate> findByRun(String runId) {
        return jdbc.sql("select * from erasure_certificate where run_id = :run").param("run", runId)
                .query(CertificateRepository::map).optional();
    }

    public Optional<Certificate> find(UUID id) {
        return jdbc.sql("select * from erasure_certificate where id = :id").param("id", id)
                .query(CertificateRepository::map).optional();
    }

    /** Day 14: the one change a certificate ever gets (V10's trigger refuses any other). */
    public void sign(UUID id, String signature, String keyId) {
        jdbc.sql("update erasure_certificate set signature = :sig, key_id = :key where id = :id and signature is null")
                .param("sig", signature).param("key", keyId).param("id", id).update();
    }

    /** Oldest first. */
    public List<UUID> unsigned() {
        return jdbc.sql("select id from erasure_certificate where signature is null order by issued_at")
                .query((rs, n) -> rs.getObject("id", UUID.class)).list();
    }

    public List<Certificate> all() {
        return jdbc.sql("select * from erasure_certificate order by issued_at").query(CertificateRepository::map).list();
    }

    /** Newest first. */
    public List<Certificate> findBySubject(UUID subjectId) {
        return jdbc.sql("select * from erasure_certificate where subject_id = :sid order by issued_at desc")
                .param("sid", subjectId).query(CertificateRepository::map).list();
    }

    private static Certificate map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Certificate(rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class),
                rs.getString("workflow_id"), rs.getString("run_id"), rs.getInt("score"), rs.getString("grade"),
                rs.getString("body"), rs.getString("body_sha256"), rs.getString("signature"), rs.getString("key_id"),
                rs.getTimestamp("issued_at").toInstant().toString());
    }
}
