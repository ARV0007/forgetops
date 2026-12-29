package com.forgetops.subject;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Plain SQL on purpose: we want to see exactly which bytes go in and out. */
@Repository
public class SubjectRepository {

    private static final RowMapper<Subject> SUBJECT = (rs, rowNum) -> new Subject(
            rs.getObject("id", UUID.class),
            rs.getString("external_ref"),
            rs.getString("key_name"),
            SubjectStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant(),
            toInstant(rs.getTimestamp("shredded_at")));

    private static final RowMapper<PersonalRecordRow> RECORD = (rs, rowNum) -> new PersonalRecordRow(
            rs.getObject("id", UUID.class),
            rs.getObject("subject_id", UUID.class),
            rs.getString("field"),
            rs.getString("purpose"),
            rs.getString("wrapped_dek"),
            rs.getBytes("ciphertext"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcClient jdbc;

    public SubjectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertSubject(UUID id, String externalRef, String keyName) {
        jdbc.sql("insert into data_subject (id, external_ref, key_name) values (:id, :ref, :key)")
                .param("id", id)
                .param("ref", externalRef)
                .param("key", keyName)
                .update();
    }

    public Optional<Subject> findById(UUID id) {
        return jdbc.sql("select * from data_subject where id = :id")
                .param("id", id)
                .query(SUBJECT)
                .optional();
    }

    public List<Subject> findAllById(Collection<UUID> ids) {
        return ids.isEmpty() ? List.of() : jdbc.sql("select * from data_subject where id in (:ids)")
                .param("ids", ids)
                .query(SUBJECT)
                .list();
    }

    public Optional<Subject> findByExternalRef(String externalRef) {
        return jdbc.sql("select * from data_subject where external_ref = :ref")
                .param("ref", externalRef)
                .query(SUBJECT)
                .optional();
    }

    public List<Subject> findAll() {
        return jdbc.sql("select * from data_subject order by created_at")
                .query(SUBJECT)
                .list();
    }

    public void markShredded(UUID id, Instant at) {
        jdbc.sql("update data_subject set status = 'SHREDDED', shredded_at = :at where id = :id")
                .param("at", Timestamp.from(at))
                .param("id", id)
                .update();
    }

    public void insertRecord(PersonalRecordRow row) {
        jdbc.sql("""
                        insert into personal_record (id, subject_id, field, purpose, wrapped_dek, ciphertext)
                        values (:id, :subjectId, :field, :purpose, :wrappedDek, :ciphertext)
                        """)
                .param("id", row.id())
                .param("subjectId", row.subjectId())
                .param("field", row.field())
                .param("purpose", row.purpose())
                .param("wrappedDek", row.wrappedDek())
                .param("ciphertext", row.ciphertext())
                .update();
    }

    public List<PersonalRecordRow> findRecords(UUID subjectId) {
        return jdbc.sql("select * from personal_record where subject_id = :sid order by created_at")
                .param("sid", subjectId)
                .query(RECORD)
                .list();
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
