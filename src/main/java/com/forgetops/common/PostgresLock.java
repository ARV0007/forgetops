package com.forgetops.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * A Postgres advisory lock: a named lock that belongs to a transaction, not to a row. If the app dies, the
 * connection closes and the lock is free again, so nobody has to clean up. Waiting costs a database connection,
 * so callers queue up in their own JVM first (SharedRun) and at most one per instance waits here.
 */
@Component
public class PostgresLock implements ClusterLock {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public PostgresLock(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public <T> T alone(String name, Supplier<T> work) {
        return tx.execute(status -> {
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:name, 0))").param("name", "forgetops:" + name)
                    .query((rs, n) -> 0).list();
            return work.get();
        });
    }
}
