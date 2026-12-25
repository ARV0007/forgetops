package com.forgetops.notary;

import com.forgetops.notary.NotaryModel.LogEntry;
import com.forgetops.notary.NotaryModel.NotaryKey;
import com.forgetops.notary.NotaryModel.TreeHead;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Day 14: append-only tables (V10 refuses updates and deletes). */
@Repository
public class NotaryRepository {

    private static final long LOG_LOCK = 0x466f72676574L;       // any fixed number: "one appender at a time"

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public NotaryRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** One transaction, one appender: two apps can't both write entry 7. */
    public <T> T exclusively(Supplier<T> work) {
        return tx.execute(status -> {
            jdbc.sql("select pg_advisory_xact_lock(:id)").param("id", LOG_LOCK).query((rs, n) -> 0).list();
            return work.get();
        });
    }

    public void saveKey(NotaryKey k) {
        jdbc.sql("""
                        insert into notary_key (key_id, algorithm, public_key, first_used_at)
                        values (:id, :alg, :pub, :at) on conflict (key_id) do nothing
                        """)
                .param("id", k.keyId()).param("alg", k.algorithm()).param("pub", k.publicKey())
                .param("at", Timestamp.from(Instant.parse(k.firstUsedAt()))).update();
    }

    public List<NotaryKey> keys() {
        return jdbc.sql("select * from notary_key order by first_used_at").query((rs, n) -> new NotaryKey(
                rs.getString("key_id"), rs.getString("algorithm"), rs.getString("public_key"),
                rs.getTimestamp("first_used_at").toInstant().toString())).list();
    }

    public void append(LogEntry e) {
        jdbc.sql("insert into notary_log (leaf_index, certificate_id, leaf_input, leaf_hash) values (:i, :c, :in, :h)")
                .param("i", e.index()).param("c", e.certificateId()).param("in", e.leafInput()).param("h", e.leafHash())
                .update();
    }

    public List<LogEntry> entries() {
        return jdbc.sql("select * from notary_log order by leaf_index").query((rs, n) -> new LogEntry(
                rs.getLong("leaf_index"), rs.getObject("certificate_id", UUID.class), rs.getString("leaf_input"),
                rs.getString("leaf_hash"))).list();
    }

    public void saveHead(TreeHead h) {
        jdbc.sql("""
                        insert into notary_head (tree_size, root_hash, signed_at, note, signature, key_id)
                        values (:size, :root, :at, :note, :sig, :key)
                        """)
                .param("size", h.treeSize()).param("root", h.rootHash())
                .param("at", Timestamp.from(Instant.parse(h.signedAt()))).param("note", h.note())
                .param("sig", h.signature()).param("key", h.keyId()).update();
    }

    public List<TreeHead> heads() {
        return jdbc.sql("select * from notary_head order by tree_size").query((rs, n) -> new TreeHead(
                rs.getLong("tree_size"), rs.getString("root_hash"), rs.getTimestamp("signed_at").toInstant().toString(),
                rs.getString("note"), rs.getString("signature"), rs.getString("key_id"))).list();
    }

    public Optional<TreeHead> latestHead() {
        List<TreeHead> all = heads();
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
    }
}
