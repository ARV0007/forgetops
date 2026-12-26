package com.forgetops.company;

import com.forgetops.common.SqlArrays;
import com.forgetops.unlearn.SisaClassifier;
import com.forgetops.unlearn.SisaClassifier.Checkpoint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Day 16: the company's training rows, opt-outs and model checkpoints. */
@Repository
public class IntentModelRepository {

    private static final long MODEL_LOCK = 0x5349534131364cL;      // one trainer at a time

    /** One customer message, copied for training. */
    public record TrainingRow(UUID id, UUID sourceMessage, String customerRef, String text, String label, int shard,
                              int slice, List<UUID> passportIds) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public IntentModelRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public <T> T exclusively(Supplier<T> work) {
        return tx.execute(status -> {
            jdbc.sql("select pg_advisory_xact_lock(:id)").param("id", MODEL_LOCK).query((rs, n) -> 0).list();
            return work.get();
        });
    }

    public List<TrainingRow> rows() {
        return jdbc.sql("select * from company_training_example order by id").query((rs, n) -> new TrainingRow(
                rs.getObject("id", UUID.class), rs.getObject("source_message", UUID.class), rs.getString("customer_ref"),
                rs.getString("text"), rs.getString("label"), rs.getInt("shard"), rs.getInt("slice"),
                SqlArrays.uuids(rs.getArray("passport_ids")))).list();
    }

    public void insert(TrainingRow r) {
        jdbc.sql("""
                        insert into company_training_example (id, source_message, customer_ref, text, label, shard, slice, passport_ids)
                        values (:id, :src, :ref, :text, :label, :shard, :slice, cast(:passports as uuid[]))
                        """)
                .param("id", r.id()).param("src", r.sourceMessage()).param("ref", r.customerRef()).param("text", r.text())
                .param("label", r.label()).param("shard", r.shard()).param("slice", r.slice())
                .param("passports", SqlArrays.uuidLiteralOrEmpty(r.passportIds())).update();
    }

    public void updateText(UUID id, String text) {
        jdbc.sql("update company_training_example set text = :t where id = :id").param("t", text).param("id", id).update();
    }

    public int delete(Collection<UUID> ids) {
        return ids.isEmpty() ? 0 : jdbc.sql("delete from company_training_example where id in (:ids)").param("ids", ids).update();
    }

    public void optOut(String fingerprint) {
        jdbc.sql("insert into company_training_optout (fingerprint) values (:f) on conflict do nothing").param("f", fingerprint).update();
    }

    public boolean optedOut(String fingerprint) {
        return jdbc.sql("select count(*) from company_training_optout where fingerprint = :f").param("f", fingerprint)
                .query(Long.class).single() > 0;
    }

    public List<Checkpoint> checkpoints() {
        return jdbc.sql("select * from company_model_checkpoint order by shard, slice").query((rs, n) -> new Checkpoint(
                rs.getInt("shard"), rs.getInt("slice"), SisaClassifier.fromBytes(rs.getBytes("weights")),
                rs.getString("data_sha256"), rs.getInt("examples"))).list();
    }

    /** Overwrites: an old checkpoint is a copy of what it learned, so none is kept. */
    public void save(Checkpoint c) {
        jdbc.sql("""
                        insert into company_model_checkpoint (shard, slice, weights, weights_sha256, data_sha256, examples)
                        values (:shard, :slice, :w, :wsha, :dsha, :n)
                        on conflict (shard, slice) do update set weights = excluded.weights, trained_at = now(),
                            weights_sha256 = excluded.weights_sha256, data_sha256 = excluded.data_sha256, examples = excluded.examples
                        """)
                .param("shard", c.shard()).param("slice", c.slice()).param("w", SisaClassifier.toBytes(c.weights()))
                .param("wsha", c.weightsSha256()).param("dsha", c.dataSha256()).param("n", c.examples()).update();
    }
}
