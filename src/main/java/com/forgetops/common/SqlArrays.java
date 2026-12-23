package com.forgetops.common;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Postgres uuid[] and text[] helpers for plain JDBC.
 * Write: pass the {a,b,c} text literal and cast it in SQL: cast(:ids as uuid[]).
 * Read:  rs.getArray(...) comes back as UUID[] from pgjdbc.
 */
public final class SqlArrays {

    private SqlArrays() {
    }

    public static String uuidLiteral(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
    }

    /** Like {@link #uuidLiteral} but writes '{}' for an empty list (for NOT NULL columns). */
    public static String uuidLiteralOrEmpty(Collection<UUID> ids) {
        String literal = uuidLiteral(ids);
        return literal == null ? "{}" : literal;
    }

    public static List<UUID> uuids(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        Object[] values = (Object[]) array.getArray();
        List<UUID> out = new ArrayList<>(values.length);
        for (Object v : values) {
            out.add(v instanceof UUID u ? u : UUID.fromString(v.toString()));
        }
        return List.copyOf(out);
    }

    /** {"a","b"} with quotes and backslashes escaped, for cast(:x as text[]). Never null: '{}' when empty. */
    public static String textLiteral(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        return values.stream()
                .map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "{", "}"));
    }

    public static List<String> texts(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        Object[] values = (Object[]) array.getArray();
        List<String> out = new ArrayList<>(values.length);
        for (Object v : values) {
            out.add(v == null ? "" : v.toString());
        }
        return List.copyOf(out);
    }
}
