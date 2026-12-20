package com.forgetops.lineage;

import com.forgetops.lineage.LineageModel.DataStore;
import com.forgetops.lineage.LineageModel.ErasureMethod;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class StoreRepository {

    private static final RowMapper<DataStore> STORE = (rs, rowNum) -> new DataStore(
            rs.getString("name"),
            rs.getString("kind"),
            ErasureMethod.valueOf(rs.getString("erasure_method")),
            rs.getString("description"));

    private final JdbcClient jdbc;

    public StoreRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<DataStore> findAll() {
        return jdbc.sql("select * from data_store order by name").query(STORE).list();
    }

    public Optional<DataStore> find(String name) {
        return jdbc.sql("select * from data_store where name = :name").param("name", name).query(STORE).optional();
    }
}
