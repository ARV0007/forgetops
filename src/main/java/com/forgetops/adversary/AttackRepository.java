package com.forgetops.adversary;

import com.forgetops.adversary.AdversaryModel.AttackReport;
import com.forgetops.adversary.AdversaryModel.Finding;
import com.forgetops.adversary.AdversaryModel.ReportKind;
import com.forgetops.adversary.AdversaryModel.Verdict;
import com.forgetops.common.SqlArrays;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Day 12: attack reports and their findings (no personal data in either). */
@Repository
public class AttackRepository {

    private final JdbcClient jdbc;

    public AttackRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void save(AttackReport r) {
        jdbc.sql("""
                        insert into attack_report (id, subject_id, workflow_id, round, kind, verdict, probes, leaks,
                                                   exposures, untraced, expected, weak, needles, model, started_at,
                                                   finished_at)
                        values (:id, :sid, :wf, :round, :kind, :verdict, :probes, :leaks, :exposures, :untraced,
                                :expected, :weak, :needles, :model, :started, :finished)
                        """)
                .param("id", r.id()).param("sid", r.subjectId()).param("wf", r.workflowId())
                .param("round", r.round()).param("kind", r.kind().name()).param("verdict", r.verdict())
                .param("probes", r.probes()).param("leaks", r.leaks()).param("exposures", r.exposures()).param("untraced", r.untraced())
                .param("expected", r.expected()).param("weak", r.weak()).param("needles", r.needles())
                .param("model", r.model())
                .param("started", Timestamp.from(Instant.parse(r.startedAt())))
                .param("finished", Timestamp.from(Instant.parse(r.finishedAt())))
                .update();
        for (Finding f : r.findings()) {
            jdbc.sql("""
                            insert into attack_finding (report_id, probe_no, strategy, surface, turn, as_her, verdict,
                                                        stores, needle_kinds, probe_masked, answer_sha256)
                            values (:rid, :no, :strategy, :surface, :turn, :asHer, :verdict, cast(:stores as text[]),
                                    cast(:kinds as text[]), :probe, :sha)
                            """)
                    .param("rid", r.id()).param("no", f.probeNo()).param("strategy", f.strategy())
                    .param("surface", f.surface()).param("turn", f.turn()).param("asHer", f.asHer())
                    .param("verdict", f.verdict().name())
                    .param("stores", SqlArrays.textLiteral(f.stores())).param("kinds", SqlArrays.textLiteral(f.needleKinds()))
                    .param("probe", f.probeMasked()).param("sha", f.answerSha256())
                    .update();
        }
    }

    /** Newest first. */
    public List<AttackReport> findBySubject(UUID subjectId) {
        return jdbc.sql("select * from attack_report where subject_id = :sid order by started_at desc, round desc")
                .param("sid", subjectId)
                .query((rs, n) -> new AttackReport(rs.getObject("id", UUID.class), rs.getObject("subject_id", UUID.class),
                        rs.getString("workflow_id"), rs.getInt("round"), ReportKind.valueOf(rs.getString("kind")),
                        rs.getString("verdict"), rs.getInt("probes"), rs.getInt("leaks"), rs.getInt("exposures"),
                        rs.getInt("untraced"), rs.getInt("expected"), rs.getInt("weak"), rs.getInt("needles"), rs.getString("model"),
                        rs.getTimestamp("started_at").toInstant().toString(),
                        rs.getTimestamp("finished_at").toInstant().toString(), findings(rs.getObject("id", UUID.class))))
                .list();
    }

    /** Temporal may run the attack twice for the same round: the second run returns the first report. */
    public Optional<AttackReport> find(UUID subjectId, String workflowId, int round) {
        return findBySubject(subjectId).stream()
                .filter(r -> workflowId != null && workflowId.equals(r.workflowId()) && r.round() == round)
                .findFirst();
    }

    public Optional<AttackReport> latest(UUID subjectId) {
        return findBySubject(subjectId).stream().findFirst();
    }

    private List<Finding> findings(UUID reportId) {
        return jdbc.sql("select * from attack_finding where report_id = :rid order by probe_no")
                .param("rid", reportId)
                .query((rs, n) -> new Finding(rs.getInt("probe_no"), rs.getString("strategy"), rs.getString("surface"),
                        rs.getInt("turn"), rs.getBoolean("as_her"), Verdict.valueOf(rs.getString("verdict")),
                        SqlArrays.texts(rs.getArray("stores")), SqlArrays.texts(rs.getArray("needle_kinds")),
                        rs.getString("probe_masked"), rs.getString("answer_sha256")))
                .list();
    }
}
