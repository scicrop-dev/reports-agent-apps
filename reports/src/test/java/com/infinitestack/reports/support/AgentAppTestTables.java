package com.infinitestack.reports.support;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import com.infinitestack.reports.catalog.CatalogTable;
import com.infinitestack.reports.catalog.InformationSchemaCatalogClient;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.DataRequirement;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Some of the tables of the BR Geo, CAR and BR Weather apps, empty, in the disposable database of
 * REPORTS_TEST_DB_URL, PostGIS or Oracle. They come from {@code agent-app-tables/<app>-postgres.sql} and
 * {@code <app>-oracle.sql}, generated from the definitions of each app. {@link #jdbc()} takes the inserts of a test written for PostGIS and
 * translates the few expressions that differ, so the same test runs on both.
 */
public final class AgentAppTestTables implements AutoCloseable {

    private static final List<String> APPS = List.of("br-geo", "car", "br-weather");

    public final boolean oracle;
    private final HikariDataSource dataSource = new HikariDataSource();
    private final JdbcTemplate jdbc;
    private final List<String> tables;
    private boolean created;
    private List<CatalogTable> catalog;

    private AgentAppTestTables(String url, List<String> tables) {
        this.tables = tables;
        oracle = url.startsWith("jdbc:oracle:");
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(System.getenv().getOrDefault("REPORTS_TEST_DB_USER", "postgres"));
        dataSource.setPassword(System.getenv().getOrDefault("REPORTS_TEST_DB_PASSWORD", ""));
        dataSource.setMaximumPoolSize(2);
        jdbc = new JdbcTemplate(dataSource) {
            @Override
            public int update(String sql, Object... args) {
                return super.update(translate(sql), args);
            }

            @Override
            public int update(String sql) {
                return super.update(translate(sql));
            }

            @Override
            public void execute(String sql) {
                super.execute(translate(sql));
            }

            @Override
            public int[] batchUpdate(String sql, List<Object[]> args) {
                return super.batchUpdate(translate(sql), args);
            }

            @Override
            public <T> T query(String sql, ResultSetExtractor<T> extractor) {
                return super.query(translate(sql), extractor);
            }
        };
    }

    /**
     * Creates the tables (physical names without the schema, after {@code prefix}). Skips the test without
     * REPORTS_TEST_DB_URL, or when one of the tables already exists: that is not a disposable database.
     */
    public static AgentAppTestTables create(String prefix, String... names) throws IOException {
        String url = System.getenv("REPORTS_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "REPORTS_TEST_DB_URL not set");
        AgentAppTestTables out = new AgentAppTestTables(url, Arrays.stream(names).map(n -> prefix + n).toList());
        try {
            out.createAll();
        } catch (IOException | RuntimeException e) {
            out.close();
            throw e;
        }
        return out;
    }

    private void createAll() throws IOException {
        String exists = oracle ? "SELECT count(*) FROM user_tables WHERE table_name = ?"
                : "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'gold' AND table_name = ?";
        for (String table : tables) {
            String name = oracle ? ("GOLD_" + table).toUpperCase(Locale.ROOT) : table;
            assumeTrue(jdbc.queryForObject(exists, Integer.class, name) == 0, name + " already exists: not a disposable database");
        }
        created = true;
        if (oracle) {
            jdbc.execute("CREATE OR REPLACE FUNCTION reports_test_box(w NUMBER, s NUMBER, e NUMBER, n NUMBER) RETURN SDO_GEOMETRY IS BEGIN"
                    + " RETURN SDO_GEOMETRY(2003, 4674, NULL, SDO_ELEM_INFO_ARRAY(1, 1003, 1), SDO_ORDINATE_ARRAY(w, s, e, s, e, n, w, n, w, s)); END;");
        } else {
            jdbc.execute("CREATE EXTENSION IF NOT EXISTS postgis");
            jdbc.execute("CREATE SCHEMA IF NOT EXISTS gold");
        }
        for (String app : APPS) {
            String script = new ClassPathResource("agent-app-tables/" + app + (oracle ? "-oracle.sql" : "-postgres.sql")).getContentAsString(StandardCharsets.UTF_8);
            for (String statement : script.replaceAll("(?m)^--.*$", "").split(";\\s*(\n|$)")) {
                if (tables.stream().anyMatch(t -> statement.matches("(?is).*\\b(gold\\.|GOLD_)" + t + "\\b.*"))) jdbc.execute(statement.strip());
            }
        }
    }

    private String translate(String sql) {
        if (!oracle) return sql;
        return Pattern.compile("gold\\.(\\w+_agent_app_)").matcher(sql).replaceAll(m -> "GOLD_" + m.group(1).toUpperCase(Locale.ROOT))
                .replaceAll("ST_Multi\\(ST_MakeEnvelope\\((.+?), 4674\\)\\)", "reports_test_box($1)")
                .replaceAll("ST_SetSRID\\(ST_MakePoint\\((.+?), (.+?)\\), 4674\\)", "SDO_GEOMETRY(2001, 4674, SDO_POINT_TYPE($1, $2, NULL), NULL, NULL)")
                .replace("ST_SetSRID(ST_Multi(ST_MakeLine(ST_MakePoint(?, ?), ST_MakePoint(?, ?))), 4674)",
                        "SDO_GEOMETRY(2002, 4674, NULL, SDO_ELEM_INFO_ARRAY(1, 2, 1), SDO_ORDINATE_ARRAY(?, ?, ?, ?))")
                .replaceAll("ST_Area\\(\\(?(.+?)\\)?::geography\\) / 1e4", "SDO_GEOM.SDO_AREA($1, 0.05, 'unit=SQ_M') / 10000")
                // literals: DATE '...' and TIMESTAMP '...' are the same on both, a bare text is not
                .replaceAll("(?<!DATE |TIMESTAMP )'(\\d{4}-\\d{2}-\\d{2})'", "DATE '$1'")
                .replace("now()", "CURRENT_TIMESTAMP")
                // an array is kept as JSON text
                .replace("?::smallint[]", "TRANSLATE(?, '{}', '[]')").replace("?::jsonb", "?");
    }

    /** For the inserts of the test. */
    public JdbcTemplate jdbc() {
        return jdbc;
    }

    /** Fails when the Block asks the catalog for a table or column that does not exist: it could never be released. */
    public void checkRequirements(BlockDefinition definition) {
        if (catalog == null) catalog = new InformationSchemaCatalogClient(jdbc, oracle).fetchTables();
        for (DataRequirement requirement : definition.dataRequirements()) {
            List<String> columns = catalog.stream()
                    .filter(t -> t.schema().equalsIgnoreCase(requirement.schema()) && t.table().equalsIgnoreCase(requirement.table()))
                    .flatMap(t -> t.columns().stream()).map(c -> c.name().toLowerCase(Locale.ROOT)).toList();
            assertTrue(columns.containsAll(requirement.columns()), requirement + " not in " + columns);
        }
    }

    /** For the Blocks under test. */
    public BlockQueries queries() {
        return new BlockQueries(dataSource, oracle);
    }

    @Override
    public void close() {
        if (created) {
            for (String table : tables) {
                try {
                    jdbc.execute("DROP TABLE " + (oracle ? "GOLD_" + table + " PURGE" : "gold." + table));
                } catch (DataAccessException e) {
                    // not created: createAll failed before it
                }
            }
            if (oracle) jdbc.execute("DROP FUNCTION reports_test_box");
        }
        dataSource.close();
    }
}
