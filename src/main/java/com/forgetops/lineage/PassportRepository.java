package com.forgetops.lineage;

import com.forgetops.common.SqlArrays;
import com.forgetops.lineage.LineageModel.Passport;
import com.forgetops.lineage.LineageModel.PassportKind;
import com.forgetops.lineage.LineageModel.PassportStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
public class PassportRepository {

    private static final RowMapper<Passport> PASSPORT = (rs, rowNum) -> new Passport(
            rs.getObject("id", UUID.class),
            rs.getObject("subject_id", UUID.class),
            rs.getString("store"),
            rs.getString("locator"),
            rs.getString("purpose"),
            PassportKind.valueOf(rs.getString("kind")),
            PassportStatus.valueOf(rs.getString("status")),
            SqlArrays.uuids(rs.getArray("derived_from")),
            rs.getTimestamp("created_at").toInstant(),
            toInstant(rs.getTimestamp("status_changed_at")));

    private final JdbcClient jdbc;

    public PassportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Passport p) {
        jdbc.sql("""
                        insert into data_passport (id, subject_id, store, locator, purpose, kind, status, derived_from)
                        values (:id, :subjectId, :store, :locator, :purpose, :kind, :status, cast(:derivedFrom as uuid[]))
                        """)
                .param("id", p.id())
                .param("subjectId", p.subjectId())
                .param("store", p.store())
                .param("locator", p.locator())
                .param("purpose", p.purpose())
                .param("kind", p.kind().name())
                .param("status", p.status().name())
                .param("derivedFrom", SqlArrays.uuidLiteral(p.derivedFrom()))
                .update();
    }

    public Optional<Passport> findById(UUID id) {
        return jdbc.sql("select * from data_passport where id = :id").param("id", id).query(PASSPORT).optional();
    }

    public List<Passport> findAllById(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select * from data_passport where id in (:ids)").param("ids", ids).query(PASSPORT).list();
    }

    public List<Passport> findBySubject(UUID subjectId) {
        return jdbc.sql("select * from data_passport where subject_id = :sid order by created_at")
                .param("sid", subjectId).query(PASSPORT).list();
    }

    public List<Passport> findByCopy(String store, String locator) {
        return jdbc.sql("select * from data_passport where store = :store and locator = :locator order by created_at")
                .param("store", store).param("locator", locator).query(PASSPORT).list();
    }

    /** A living copy. An erased one in the same place is history (Day 24). */
    public boolean liveCopyExists(UUID subjectId, String store, String locator) {
        return jdbc.sql("""
                        select count(*) from data_passport
                        where subject_id = :sid and store = :store and locator = :locator and status = 'LIVE'""")
                .param("sid", subjectId).param("store", store).param("locator", locator)
                .query(Integer.class).single() > 0;
    }

    /**
     * Everything made from this copy, at any depth (chunk -> summary -> cached answer ...).
     * A recursive CTE walks the derived_from links; the GIN index makes "= any(derived_from)" fast.
     * Returns passport id -> depth (1 = made directly from the root).
     */
    public Map<Passport, Integer> descendants(UUID rootId) {
        List<Map.Entry<UUID, Integer>> rows = jdbc.sql("""
                        with recursive tree (id, depth) as (
                            select p.id, 1 from data_passport p where :root = any (p.derived_from)
                            union all
                            select c.id, t.depth + 1
                            from data_passport c
                            join tree t on t.id = any (c.derived_from)
                        )
                        select id, min(depth) as depth from tree group by id order by min(depth)
                        """)
                .param("root", rootId)
                .query((rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getInt("depth")))
                .list();
        Map<UUID, Passport> byId = findAllById(rows.stream().map(Map.Entry::getKey).toList()).stream()
                .collect(Collectors.toMap(Passport::id, p -> p));
        Map<Passport, Integer> result = new LinkedHashMap<>();
        rows.forEach(r -> result.put(byId.get(r.getKey()), r.getValue()));
        return result;
    }

    /** After crypto-shredding: every LIVE copy in a CRYPTO_SHRED store becomes NEUTRALIZED. */
    public int neutralizeCryptoShredded(UUID subjectId) {
        return jdbc.sql("""
                        update data_passport set status = 'NEUTRALIZED', status_changed_at = now()
                        where subject_id = :sid and status = 'LIVE'
                          and store in (select name from data_store where erasure_method = 'CRYPTO_SHRED')
                        """)
                .param("sid", subjectId)
                .update();
    }

    public List<Passport> findLive(UUID subjectId, String store) {
        return jdbc.sql("select * from data_passport where subject_id = :sid and store = :store and status = 'LIVE' order by created_at")
                .param("sid", subjectId).param("store", store).query(PASSPORT).list();
    }

    /** The copy is physically gone. Returns how many passports changed. */
    public int markErased(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("update data_passport set status = 'ERASED', status_changed_at = now() where id in (:ids) and status <> 'ERASED'")
                .param("ids", ids).update();
    }

    /** The copy turned out to still exist (found again by the Cartographer): back to LIVE. */
    public void markLive(UUID id) {
        jdbc.sql("update data_passport set status = 'LIVE', status_changed_at = now() where id = :id and status <> 'LIVE'")
                .param("id", id).update();
    }

    /** Every passport (any person) for these copies of one store is now ERASED, e.g. a deleted backup file. */
    public int markErasedCopies(String store, Collection<String> locators) {
        if (locators.isEmpty()) {
            return 0;
        }
        return jdbc.sql("update data_passport set status = 'ERASED', status_changed_at = now() where store = :store and locator in (:locators) and status <> 'ERASED'")
                .param("store", store).param("locators", locators).update();
    }

    public int countLive(UUID subjectId) {
        return jdbc.sql("select count(*) from data_passport where subject_id = :sid and status = 'LIVE'")
                .param("sid", subjectId).query(Integer.class).single();
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
