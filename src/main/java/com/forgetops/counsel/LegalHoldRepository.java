package com.forgetops.counsel;

import com.forgetops.common.SqlArrays;
import com.forgetops.counsel.CounselModel.LegalHold;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class LegalHoldRepository {

    private static final RowMapper<LegalHold> HOLD = (rs, n) -> new LegalHold(
            rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class), SqlArrays.texts(rs.getArray("stores")),
            rs.getString("case_ref"), rs.getString("reason"), rs.getString("placed_by"),
            rs.getTimestamp("placed_at").toInstant(), rs.getString("released_by"),
            rs.getTimestamp("released_at") == null ? null : rs.getTimestamp("released_at").toInstant());

    private final JdbcClient jdbc;

    public LegalHoldRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(LegalHold h) {
        jdbc.sql("""
                        insert into legal_hold (id, subject_id, stores, case_ref, reason, placed_by, placed_at)
                        values (:id, :sid, cast(:stores as text[]), :caseRef, :reason, :by, :at)
                        """)
                .param("id", h.id()).param("sid", h.subjectId()).param("stores", SqlArrays.textLiteral(h.stores()))
                .param("caseRef", h.caseRef()).param("reason", h.reason()).param("by", h.placedBy())
                .param("at", Timestamp.from(h.placedAt()))
                .update();
    }

    public Optional<LegalHold> find(UUID id) {
        return jdbc.sql("select * from legal_hold where id = :id").param("id", id).query(HOLD).optional();
    }

    public List<LegalHold> findBySubject(UUID subjectId) {
        return jdbc.sql("select * from legal_hold where subject_id = :sid order by placed_at, id")
                .param("sid", subjectId).query(HOLD).list();
    }

    /** Only releases a hold that is still active; returns rows changed (0 = already released). */
    public int release(UUID id, String by, java.time.Instant at) {
        return jdbc.sql("update legal_hold set released_by = :by, released_at = :at where id = :id and released_at is null")
                .param("by", by).param("at", Timestamp.from(at)).param("id", id)
                .update();
    }
}
