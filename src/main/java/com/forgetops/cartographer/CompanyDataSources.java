package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.LocationProfile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Looks around the company's Postgres schema and its data folder, like a new auditor would:
 * list the tables and files, read the column names, peek at a few rows.
 *
 * Only reads. In production this would use a read-only database role; ForgetOps' own tables,
 * its forensic evidence and anything a registered store already covers are skipped.
 */
@Component
public class CompanyDataSources implements LocationSource {

    static final Set<String> FORGETOPS_TABLES = Set.of(
            "flyway_schema_history", "data_subject", "personal_record", "data_passport", "data_store",
            "discovered_location", "tracer_evidence", "golden_result", "legal_hold",
            "attack_report", "attack_finding", "attack_membership", "erasure_certificate",
            "notary_key", "notary_log", "notary_head", "lineage_inbox", "lineage_dead_letter",
            "key_incident", "disk_sweep");                        // PrivacyMapTest keeps this list complete
    static final Set<String> FILE_TYPES = Set.of("csv", "txt", "json", "jsonl", "log");
    static final long MAX_FILE_BYTES = 5L * 1024 * 1024;
    static final int SAMPLE_ROWS = 3;
    static final int MAX_ROWS = 10_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final Path dataDir;
    private final Path evidenceDir;

    public CompanyDataSources(JdbcClient jdbc,
                              @Value("${forgetops.cartographer.data-dir:data}") String dataDir,
                              @Value("${forgetops.forensics.evidence-dir:data/forensics}") String evidenceDir) {
        this.jdbc = jdbc;
        this.dataDir = Path.of(dataDir).toAbsolutePath().normalize();
        this.evidenceDir = Path.of(evidenceDir).toAbsolutePath().normalize();
    }

    @Override
    public List<LocationProfile> candidates(Set<String> knownLocations) {
        List<LocationProfile> out = new ArrayList<>();
        for (String table : tables()) {
            if (!FORGETOPS_TABLES.contains(table) && !knownLocations.contains("table:" + table)) {
                out.add(profileTable(table));
            }
        }
        for (Path file : files()) {
            if (!knownLocations.contains("file:" + file)) {
                out.add(profileFile(file));
            }
        }
        return out;
    }

    @Override
    public Map<String, String> contents(String locationName) {
        if (locationName.startsWith("table:")) {
            return tableRows(locationName.substring("table:".length()));
        }
        if (locationName.startsWith("file:")) {
            return fileLines(resolveInsideDataDir(locationName.substring("file:".length())));
        }
        throw new IllegalArgumentException("Unknown kind of location: " + locationName);
    }

    // ------------------------------------------------------------------ tables

    List<String> tables() {
        return jdbc.sql("""
                        select table_name from information_schema.tables
                        where table_schema = 'public' and table_type = 'BASE TABLE'
                        order by table_name""")
                .query(String.class).list();
    }

    private List<String> columns(String table) {
        return jdbc.sql("""
                        select column_name from information_schema.columns
                        where table_schema = 'public' and table_name = :t
                        order by ordinal_position""")
                .param("t", table).query(String.class).list();
    }

    private Optional<String> primaryKey(String table) {
        return jdbc.sql("""
                        select kcu.column_name
                        from information_schema.table_constraints tc
                        join information_schema.key_column_usage kcu
                          on tc.constraint_name = kcu.constraint_name and tc.table_schema = kcu.table_schema
                        where tc.table_schema = 'public' and tc.table_name = :t and tc.constraint_type = 'PRIMARY KEY'
                        order by kcu.ordinal_position
                        limit 1""")
                .param("t", table).query(String.class).optional();
    }

    private LocationProfile profileTable(String table) {
        List<Map<String, String>> samples = rows(table, SAMPLE_ROWS).stream()
                .map(row -> truncate(row, 60))
                .toList();
        return new LocationProfile("table:" + table, "TABLE", columns(table), samples);
    }

    /** "id=<primary key>" -> "col=value | col=value ..." */
    private Map<String, String> tableRows(String table) {
        String key = primaryKey(table).orElse(null);
        Map<String, String> out = new LinkedHashMap<>();
        int n = 0;
        for (Map<String, String> row : rows(table, MAX_ROWS)) {
            n++;
            String locator = key != null && row.get(key) != null ? key + "=" + row.get(key) : "row=" + n;
            out.put(locator, render(row));
        }
        return out;
    }

    /**
     * Table names come from the catalog, and are quoted anyway. Day S: and the name must be one the catalog
     * lists right now (an allowlist), so a name that reached here from anywhere else can't touch SQL.
     */
    private List<Map<String, String>> rows(String table, int limit) {
        if (!tables().contains(table) || FORGETOPS_TABLES.contains(table)) {
            throw new IllegalArgumentException("Not a company table the Cartographer may read: " + table);
        }
        String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
        return jdbc.sql("select row_to_json(t)::text from " + quoted + " t limit " + limit)
                .query(String.class).list().stream()
                .map(CompanyDataSources::parseRow)
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> parseRow(String json) {
        Map<String, Object> raw = JSON.readValue(json, LinkedHashMap.class);
        Map<String, String> row = new LinkedHashMap<>();
        raw.forEach((k, v) -> row.put(k, v == null ? "" : String.valueOf(v)));
        return row;
    }

    // ------------------------------------------------------------------ files

    List<Path> files() {
        if (!Files.isDirectory(dataDir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dataDir, 4)) {
            // Day S: a symlink is not followed (it could point anywhere on the machine).
            return walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> p.toAbsolutePath().normalize())
                    .filter(p -> !p.startsWith(evidenceDir))
                    .filter(p -> FILE_TYPES.contains(extension(p)))
                    .filter(p -> size(p) <= MAX_FILE_BYTES)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private LocationProfile profileFile(Path file) {
        String name = "file:" + dataDir.relativize(file).toString().replace('\\', '/');
        List<String> lines = readLines(file).stream().limit(SAMPLE_ROWS + 1).toList();
        if ("csv".equals(extension(file)) && !lines.isEmpty()) {
            List<String> header = Arrays.stream(lines.getFirst().split(",")).map(String::trim).toList();
            List<Map<String, String>> samples = new ArrayList<>();
            for (String line : lines.subList(1, lines.size())) {
                String[] cells = line.split(",", -1);
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < header.size(); i++) {
                    row.put(header.get(i), i < cells.length ? cells[i].trim() : "");
                }
                samples.add(truncate(row, 60));
            }
            return new LocationProfile(name, "FILE", header, samples);
        }
        List<Map<String, String>> samples = lines.stream().limit(SAMPLE_ROWS)
                .map(l -> truncate(Map.of("line", l), 200)).toList();
        return new LocationProfile(name, "FILE", List.of("line"), samples);
    }

    /** "L<n>" -> the line */
    private Map<String, String> fileLines(Path file) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> lines = readLines(file);
        for (int i = 0; i < lines.size() && i < MAX_ROWS; i++) {
            out.put("L" + (i + 1), lines.get(i));
        }
        return out;
    }

    /** The Cartographer must never become a way to read arbitrary files. */
    private Path resolveInsideDataDir(String relative) {
        Path resolved = dataDir.resolve(relative).toAbsolutePath().normalize();
        if (!resolved.startsWith(dataDir) || resolved.startsWith(evidenceDir)) {
            throw new IllegalArgumentException("Not a data file the Cartographer may read: " + relative);
        }
        return resolved;
    }

    private static List<String> readLines(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String extension(Path p) {
        String name = p.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    static String render(Map<String, String> row) {
        StringBuilder out = new StringBuilder();
        row.forEach((k, v) -> {
            if (!out.isEmpty()) {
                out.append(" | ");
            }
            out.append(k).append('=').append(v);
        });
        return out.toString();
    }

    private static Map<String, String> truncate(Map<String, String> row, int max) {
        Map<String, String> out = new LinkedHashMap<>();
        row.forEach((k, v) -> out.put(k, v != null && v.length() > max ? v.substring(0, max) + "..." : v));
        return out;
    }
}
