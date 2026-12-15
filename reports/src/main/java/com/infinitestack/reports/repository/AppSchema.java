package com.infinitestack.reports.repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import com.infinitestack.reports.config.DestinationDbProperties;

/**
 * Where the tables of this app live, and what changes in their SQL between PostgreSQL and Oracle.
 *
 * <h3>Why a schema of its own</h3>
 * An Agent App writes into the customer's destination database — the same one holding their
 * business tables. Landing its tables in {@code public} puts them in the middle of everything the
 * customer owns: hard to tell apart, easy to trip over on a dump, and impossible to grant or revoke
 * as a unit. A dedicated schema makes "everything the apps created" a single, addressable thing.
 *
 * <h3>Oracle</h3>
 * There a schema is a user, so the app schema becomes a prefix in the connecting user's schema
 * ({@code ISAPP.APPS_REPORTS_REPORT}), the same rule as the other apps. jsonb and text are CLOB.
 *
 * <h3>Why the SQL is qualified instead of relying on search_path</h3>
 * Setting {@code search_path} on the connection would look tidier, but it is not deterministic
 * here: Postgres accepts a {@code search_path} naming a schema that does not exist yet and silently
 * falls through to the next one. Between the pool opening its first connection and the schema being
 * created, a {@code CREATE TABLE} would land in {@code public} — and nothing would report it.
 * Qualifying every statement removes the ordering question entirely.
 */
@Component
public class AppSchema {

    /** Guards against a configured name being pasted into DDL — it is config, but it is still SQL. */
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");

    private static final String DEFAULT = "apps";

    private final String configured;
    private final DestinationDbProperties db;

    public AppSchema(@Value("${infinitestack.app.schema:apps}") String configured, DestinationDbProperties db) {
        this.configured = configured;
        this.db = db;
    }

    public boolean isOracle() {
        return db.isOracle();
    }

    public String name() {
        String candidate = (configured == null || configured.isBlank()) ? DEFAULT : configured.trim();
        if (!SAFE_IDENTIFIER.matcher(candidate).matches()) {
            throw new IllegalStateException("Invalid schema name in infinitestack.app.schema: '"
                    + candidate + "'. Use only letters, digits and underscore.");
        }
        return candidate;
    }

    /** Fully qualified name of a table owned by this app. */
    public String table(String bareName) {
        if (isOracle()) return db.oracleSchema() + "." + (name() + "_" + bareName).toUpperCase(Locale.ROOT);
        return name() + "." + bareName;
    }

    /** The placeholder of a JSON value, passed as its text. */
    String jsonParam() {
        return isOracle() ? "?" : "?::jsonb";
    }

    /** Inserts one row and returns the {@code id} the database gave it. */
    static long insert(JdbcTemplate jdbc, String sql, Object... args) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[] {"id"});
            new ArgumentPreparedStatementSetter(args).setValues(statement);
            return statement;
        }, key);
        return key.getKey().longValue();
    }

    /** An instant as a statement parameter, with its offset: it does not depend on the session time zone. */
    static OffsetDateTime at(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** A NOT NULL text of the app: Oracle stores the empty string as NULL. */
    static String text(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? "" : value;
    }
}
