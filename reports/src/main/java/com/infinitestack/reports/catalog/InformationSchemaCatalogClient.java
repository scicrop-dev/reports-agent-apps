package com.infinitestack.reports.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Fallback for local development, when there is no host to ask: treats every table of the
 * bronze/silver/gold schemas of the database as catalogued. It knows nothing about freshness, so
 * {@code lastUpdate} is always null.
 *
 * <p>On Oracle a schema is a user, so there the layer is a prefix of the table in the connecting user's
 * schema: {@code GOLD_X} is listed as {@code gold.x}.
 */
public class InformationSchemaCatalogClient implements CatalogClient {

    private static final String POSTGRES_SQL = """
            SELECT table_schema, table_name, column_name, data_type
              FROM information_schema.columns
             WHERE table_schema IN ('bronze', 'silver', 'gold')
             ORDER BY table_schema, table_name, ordinal_position
            """;

    private static final String ORACLE_SQL = """
            SELECT LOWER(SUBSTR(table_name, 1, INSTR(table_name, '_') - 1)) AS table_schema,
                   LOWER(SUBSTR(table_name, INSTR(table_name, '_') + 1)) AS table_name,
                   LOWER(column_name) AS column_name, data_type
              FROM user_tab_columns
             WHERE REGEXP_LIKE(table_name, '^(BRONZE|SILVER|GOLD)_.')
             ORDER BY 1, 2, column_id
            """;

    private final JdbcTemplate jdbc;
    private final boolean oracle;

    public InformationSchemaCatalogClient(JdbcTemplate jdbc, boolean oracle) {
        this.jdbc = jdbc;
        this.oracle = oracle;
    }

    @Override
    public List<CatalogTable> fetchTables() {
        Map<String, List<CatalogColumn>> columns = new LinkedHashMap<>();
        jdbc.query(oracle ? ORACLE_SQL : POSTGRES_SQL, rs -> {
            String key = rs.getString("table_schema") + "." + rs.getString("table_name");
            columns.computeIfAbsent(key, k -> new ArrayList<>())
                    .add(new CatalogColumn(rs.getString("column_name"), rs.getString("data_type"), null, null));
        });
        List<CatalogTable> tables = new ArrayList<>();
        columns.forEach((key, cols) -> {
            int dot = key.indexOf('.');
            tables.add(new CatalogTable("information_schema", "Local database", "database", true,
                    key.substring(0, dot), key.substring(dot + 1), null, null, cols));
        });
        return tables;
    }

    @Override
    public String origin() {
        return "information_schema";
    }
}
