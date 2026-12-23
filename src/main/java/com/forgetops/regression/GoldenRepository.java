package com.forgetops.regression;

import com.forgetops.common.SqlArrays;
import com.forgetops.regression.GoldenModel.Result;
import com.forgetops.regression.GoldenModel.Stored;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.Map;

/** golden_result: hashes only. Running the same suite and label again replaces the old row. */
@Repository
public class GoldenRepository {

    private final JdbcClient jdbc;

    public GoldenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void save(String suite, String label, Result r) {
        jdbc.sql("""
                        insert into golden_result (suite, label, question_id, evidence_sha256, answer_sha256, repeatable, missing)
                        values (:suite, :label, :qid, :ev, :ans, :rep, cast(:missing as text[]))
                        on conflict (suite, label, question_id) do update set
                            evidence_sha256 = excluded.evidence_sha256, answer_sha256 = excluded.answer_sha256,
                            repeatable = excluded.repeatable, missing = excluded.missing, created_at = now()""")
                .param("suite", suite).param("label", label).param("qid", r.id())
                .param("ev", r.evidenceSha256()).param("ans", r.answerSha256()).param("rep", r.repeatable())
                .param("missing", SqlArrays.textLiteral(r.missing()))
                .update();
    }

    public Map<String, Stored> find(String suite, String label) {
        Map<String, Stored> out = new LinkedHashMap<>();
        jdbc.sql("select * from golden_result where suite = :suite and label = :label order by question_id")
                .param("suite", suite).param("label", label)
                .query((rs, n) -> Map.entry(rs.getString("question_id"), new Stored(
                        rs.getString("evidence_sha256"), rs.getString("answer_sha256"),
                        (Boolean) rs.getObject("repeatable"), SqlArrays.texts(rs.getArray("missing")))))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }
}
