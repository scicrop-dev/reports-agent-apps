package com.infinitestack.reports.engine.block;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.infinitestack.reports.config.DestinationDbProperties;

/**
 * How Blocks read data: through the read-only pool, inside a read-only transaction, with a
 * statement timeout so a heavy spatial query cannot hold a connection past the Block's own limit.
 * Blocks never get the app's main (writable) datasource.
 */
@Component
public class BlockQueries {

    private static final Duration TABLE_CHANGED_PAUSE = Duration.ofSeconds(4);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate readOnly;
    private final boolean oracle;

    @Autowired
    public BlockQueries(@Qualifier("blockDataSource") DataSource dataSource, DestinationDbProperties db) {
        this(dataSource, db.isOracle());
    }

    /** On PostgreSQL. */
    public BlockQueries(DataSource dataSource) {
        this(dataSource, false);
    }

    public BlockQueries(DataSource dataSource, boolean oracle) {
        this.oracle = oracle;
        this.jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        // The Oracle driver ignores Connection.setReadOnly: this sends SET TRANSACTION READ ONLY.
        transactions.setEnforceReadOnly(oracle);
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
    }

    /** Runs {@code work} in a read-only transaction whose statements are cut after {@code timeout}. */
    public <T> T read(Duration timeout, Function<JdbcTemplate, T> work) {
        try {
            return readOnce(timeout, work);
        } catch (DataAccessException e) {
            if (!oracle || !tableJustChanged(e)) throw e;
            pause();
            return readOnce(timeout, work);
        }
    }

    /**
     * ORA-01466: for some seconds after a table is created or altered (the app that owns it was just
     * installed or updated), Oracle refuses to read it in a read-only transaction.
     */
    private static boolean tableJustChanged(DataAccessException e) {
        return e.getCause() instanceof SQLException sql && sql.getErrorCode() == 1466;
    }

    private static void pause() {
        try {
            Thread.sleep(TABLE_CHANGED_PAUSE.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private <T> T readOnce(Duration timeout, Function<JdbcTemplate, T> work) {
        return readOnly.execute(status -> {
            if (oracle) {
                JdbcTemplate timed = new JdbcTemplate(jdbc.getDataSource()) {
                    @Override
                    protected RowMapper<Map<String, Object>> getColumnMapRowMapper() {
                        return new OracleRowMapper();
                    }
                };
                timed.setQueryTimeout((int) Math.max(1, timeout.toSeconds()));
                return work.apply(timed);
            }
            jdbc.execute("SET LOCAL statement_timeout = " + Math.max(1, timeout.toMillis()));
            return work.apply(jdbc);
        });
    }

    public boolean isOracle() {
        return oracle;
    }

    /** The physical name of a table: {@code gold.x}, or {@code GOLD_X} on Oracle, where the layer is a prefix in the user's schema. */
    public String table(String schema, String table) {
        return oracle ? (schema + "_" + table).toUpperCase(Locale.ROOT) : schema + "." + table;
    }

    /** A boolean column as read: Oracle keeps it as NUMBER(1). Null when the column is null. */
    public static Boolean flag(Object value) {
        return value instanceof Number n ? n.intValue() != 0 : (Boolean) value;
    }

    /** The plain template, for code that manages its own transaction (catalog fallback). */
    public JdbcTemplate jdbc() {
        return jdbc;
    }
}
