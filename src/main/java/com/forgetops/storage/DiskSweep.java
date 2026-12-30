package com.forgetops.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Day 23: "delete" in Postgres only marks a row as gone. The canary person found herself in three places afterwards:
 *
 * <ul>
 *   <li>in the table files: a normal VACUUM leaves the bytes lying in the gaps, VACUUM FULL writes the table new;</li>
 *   <li>in the statistics (pg_statistic): Postgres keeps sample values of every column to plan its queries;</li>
 *   <li>in the journal (WAL): old files are kept for reuse, contents included. Needs wal_recycle = off.</li>
 * </ul>
 *
 * This removes all three. It notes down a success only if it is sure: every table was rewritten, and no old journal
 * file is left. VACUUM FULL locks each table while it works: moments here, too long for tables of many gigabytes
 * (there: partitions, or pg_repack). What the disk itself still has of deleted files is a matter of disk encryption.
 */
@Component
public class DiskSweep {

    private static final Logger log = LoggerFactory.getLogger(DiskSweep.class);
    private static final long LOCK = 0x466F72676574L;           // "Forget": one sweep at a time, over all instances
    private static final int JOURNAL_ROUNDS = 40;

    /** coversUntil is null when nothing could be promised; then "problems" says why. */
    public record Result(Instant coversUntil, int tables, List<String> problems) {
    }

    /** waiting = copies that were erased, but may still lie in the files of Postgres. */
    public record View(Instant coversUntil, Instant finishedAt, long waiting) {
    }

    private final DataSource dataSource;
    private final JdbcClient jdbc;

    public DiskSweep(DataSource dataSource, JdbcClient jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    public View view() {
        return jdbc.sql("""
                        with last as (select covers_until, finished_at from disk_sweep order by covers_until desc limit 1)
                        select (select covers_until from last) c, (select finished_at from last) f,
                               (select count(*) from data_passport where status <> 'LIVE'
                                and status_changed_at >= coalesce((select covers_until from last), '-infinity')) w""")
                .query((rs, n) -> new View(instant(rs, "c"), instant(rs, "f"), rs.getLong("w"))).single();
    }

    /** One connection for everything: VACUUM can't run inside a transaction, and the lock belongs to the connection. */
    public Result run() {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            c.setAutoCommit(true);
            if (!one(s, "select pg_try_advisory_lock(" + LOCK + ")", rs -> rs.getBoolean(1))) {
                return new Result(null, 0, List.of("Another sweep is running"));
            }
            try {
                return sweep(c, s);
            } finally {
                s.execute("select pg_advisory_unlock(" + LOCK + ")");
                s.execute("reset lock_timeout");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The disk sweep failed: " + e.getSQLState(), e);
        }
    }

    private static Result sweep(Connection c, Statement s) throws SQLException {
        Instant started = one(s, "select clock_timestamp()", rs -> instant(rs, 1));
        // A transaction that is still open may see rows that were deleted after it began, so Postgres keeps those.
        // Promise only what was erased before the oldest of them started.
        Instant covers = one(s, """
                select least(clock_timestamp(), min(xact_start)) from pg_stat_activity
                where pid <> pg_backend_pid() and (backend_xmin is not null or backend_xid is not null)""", rs -> instant(rs, 1));
        List<String> tables = new ArrayList<>();
        try (ResultSet rs = s.executeQuery("select format('%I.%I', schemaname, tablename) from pg_tables where schemaname = 'public'")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        tables.add("pg_catalog.pg_statistic");                  // last: analyze has just replaced the old samples
        List<String> problems = new ArrayList<>();
        s.execute("set lock_timeout = '5s'");                   // rather later than holding everybody up
        for (String table : tables) {
            try {
                s.execute(table.startsWith("pg_") ? "vacuum (full) " + table : "vacuum (full, analyze) " + table);
            } catch (SQLException e) {
                problems.add(table + " could not be rewritten (" + e.getSQLState() + ")");
            }
        }
        long old = 1;
        for (int i = 0; i < JOURNAL_ROUNDS && old > 0; i++) {   // files kept for reuse are used up one by one
            s.execute("select pg_switch_wal()");
            s.execute("checkpoint");
            old = one(s, "select count(*) from pg_ls_waldir() where modification < timestamptz '" + covers + "'", rs -> rs.getLong(1));
        }
        if (old > 0) {
            problems.add(old + " old journal file(s) are still there (is wal_recycle off? is a replica or a backup behind?)");
        }
        if (!problems.isEmpty()) {
            log.warn("Disk sweep: nothing promised, {}", problems);
            return new Result(null, tables.size(), problems);
        }
        try (var insert = c.prepareStatement("insert into disk_sweep (id, covers_until, started_at, finished_at) values (?, ?, ?, clock_timestamp())")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setTimestamp(2, Timestamp.from(covers));
            insert.setTimestamp(3, Timestamp.from(started));
            insert.executeUpdate();
        }
        log.info("Disk sweep: whatever was erased before {} is gone from the files of Postgres too ({} tables)", covers, tables.size());
        return new Result(covers, tables.size(), List.of());
    }

    private interface Reader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    private static <T> T one(Statement s, String sql, Reader<T> reader) throws SQLException {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return reader.read(rs);
        }
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
