package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.ErasureMethod;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class StoreRepository {

    private static final RowMapper<DataStore> STORE = (rs, rowNum) -> new DataStore(
            rs.getString("name"),
            rs.getString("kind"),
            ErasureMethod.valueOf(rs.getString("erasure_method")),
            rs.getString("description"));

    private final JdbcClient jdbc;
    /** Day 19: stores are only ever added, never changed, and every lineage question asks for one. */
    private final Map<String, DataStore> known = new ConcurrentHashMap<>();

    public StoreRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<DataStore> findAll() {
        return jdbc.sql("select * from data_store order by name").query(STORE).list();
    }

    public Optional<DataStore> find(String name) {
        DataStore store = known.get(name);
        if (store != null) {
            return Optional.of(store);
        }
        Optional<DataStore> found = query(name);
        found.ifPresent(s -> known.put(name, s));
        return found;
    }

    private Optional<DataStore> query(String name) {
        return jdbc.sql("select * from data_store where name = :name").param("name", name).query(STORE).optional();
    }

    /** Adds a store found by the Cartographer. Does nothing if a store with that name already exists. */
    public DataStore registerIfAbsent(String name, String kind, ErasureMethod method, String description) {
        jdbc.sql("""
                insert into data_store (name, kind, erasure_method, description)
                values (:name, :kind, :method, :description)
                on conflict (name) do nothing""")
                .param("name", name).param("kind", kind).param("method", method.name())
                .param("description", description)
                .update();
        return query(name).orElseThrow();        // not remembered yet: this transaction may still fail
    }
}
