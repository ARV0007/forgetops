package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.DiscoveredLocation;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Repository
public class DiscoveredLocationRepository {

    private static final RowMapper<DiscoveredLocation> LOCATION = (rs, n) -> new DiscoveredLocation(
            rs.getString("name"), rs.getString("kind"), rs.getBoolean("personal"),
            texts(rs.getArray("personal_columns")), rs.getString("decided_by"), rs.getString("reason"),
            rs.getString("model"), rs.getTimestamp("discovered_at").toInstant());

    private final JdbcClient jdbc;

    public DiscoveredLocationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Insert, or replace the old verdict when the same place is looked at again. */
    public void save(DiscoveredLocation d) {
        jdbc.sql("""
                        insert into discovered_location (name, kind, personal, personal_columns, decided_by, reason, model)
                        values (:name, :kind, :personal, cast(:columns as text[]), :decidedBy, :reason, :model)
                        on conflict (name) do update set
                            kind = excluded.kind, personal = excluded.personal,
                            personal_columns = excluded.personal_columns, decided_by = excluded.decided_by,
                            reason = excluded.reason, model = excluded.model, discovered_at = now()""")
                .param("name", d.name()).param("kind", d.kind()).param("personal", d.personal())
                .param("columns", textArrayLiteral(d.personalColumns()))
                .param("decidedBy", d.decidedBy()).param("reason", d.reason()).param("model", d.model())
                .update();
    }

    public List<DiscoveredLocation> findAll() {
        return jdbc.sql("select * from discovered_location order by name").query(LOCATION).list();
    }

    public List<DiscoveredLocation> findPersonal() {
        return jdbc.sql("select * from discovered_location where personal order by name").query(LOCATION).list();
    }

    public Optional<DiscoveredLocation> find(String name) {
        return jdbc.sql("select * from discovered_location where name = :name").param("name", name)
                .query(LOCATION).optional();
    }

    /** {"a","b"} with quotes and backslashes escaped: column names from a CSV header can be anything. */
    static String textArrayLiteral(List<String> values) {
        return values.stream()
                .map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static List<String> texts(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((String[]) array.getArray()).toList();
    }
}
