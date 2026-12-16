package com.infinitestack.reports.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.infinitestack.reports.blocks.brgeo.EnvironmentalOverlapsBlock;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The SQL of area-environmental-overlaps against synthetic tables in a disposable PostGIS. Same rules
 * as {@link SourceBlocksSyntheticDbTest}: runs only with REPORTS_TEST_DB_URL, is skipped when any of
 * the tables already exists, and drops what it created.
 */
class EnvironmentalOverlapsSyntheticDbTest {

    private static final String BRGEO = "br_geo_agent_app_";
    private static final String CAR = "car_agent_app_";
    private static final String POLYGON = ", geom geometry(MultiPolygon, 4674), valid_to timestamptz";

    /** Table and its columns (besides the id): only what the Block reads. */
    private static final Map<String, String> TABLES = Map.ofEntries(
            Map.entry(BRGEO + "funai_indigenous_land", "no_ti text, ds_fase_ti text" + POLYGON),
            Map.entry(BRGEO + "funai_indigenous_land_study", "no_ti text, ds_fase_ti text, no_municipio text, geom geometry(Point, 4674), valid_to timestamptz"),
            Map.entry(BRGEO + "incra_quilombola_territory", "no_comunidade text, ds_fase text" + POLYGON),
            Map.entry(BRGEO + "mma_conservation_unit", "nome_uc text, categoria text, grupo text, esfera text" + POLYGON),
            Map.entry(BRGEO + "ana_river_segment", "noriocomp text, dedominial text, geom geometry(MultiLineString, 4674), valid_to timestamptz"),
            Map.entry(BRGEO + "ibama_embargo", "num_tad text, ser_tad text, sit_cancelado varchar(1), sit_desembargo text, dat_embargo timestamp,"
                    + " num_longitude_tad double precision, num_latitude_tad double precision" + POLYGON),
            Map.entry(BRGEO + "inpe_prodes_increment", "product text, year smallint" + POLYGON),
            Map.entry(BRGEO + "inpe_deter_alert", "product text, classname text, view_date date" + POLYGON),
            Map.entry(BRGEO + "ibge_biome", "edition smallint, cd_bioma integer, nm_bioma text" + POLYGON),
            Map.entry(BRGEO + "ibge_municipality", "sigla_uf text" + POLYGON),
            Map.entry(BRGEO + "task", "source_id text, partition_key text, loaded_version text, checked_at timestamptz"),
            Map.entry(CAR + "feicao", "imovel_id bigint, camada text, geom geometry(MultiPolygon, 4674), valido_ate date"),
            Map.entry(CAR + "imovel_versao", "imovel_id bigint, cod_imovel text, geometria_id bigint, ind_status text, valido_ate date"),
            Map.entry(CAR + "imovel_geometria", "imovel_id bigint, geom geometry(MultiPolygon, 4674)"),
            Map.entry(CAR + "carga", "uf text, camada text, data_publicacao date, status text, concluida_em timestamptz"));

    static HikariDataSource dataSource;
    static JdbcTemplate jdbc;
    static EnvironmentalOverlapsBlock block;
    static boolean created;

    @BeforeAll
    static void createTables() {
        String url = System.getenv("REPORTS_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "REPORTS_TEST_DB_URL not set");
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(System.getenv().getOrDefault("REPORTS_TEST_DB_USER", "postgres"));
        dataSource.setPassword(System.getenv().getOrDefault("REPORTS_TEST_DB_PASSWORD", ""));
        dataSource.setMaximumPoolSize(2);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : TABLES.keySet()) {
            Integer exists = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'gold' AND table_name = ?",
                    Integer.class, table);
            assumeTrue(exists == 0, "gold." + table + " already exists: not a disposable database");
        }
        created = true;
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS postgis");
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS gold");
        TABLES.forEach((table, columns) -> jdbc.execute("CREATE TABLE gold." + table + " (id bigserial PRIMARY KEY, " + columns + ")"));
        block = new EnvironmentalOverlapsBlock(new BlockQueries(dataSource));
        seed();
    }

    /** The area is the box (-52.10 -12.10, -52.00 -12.00), in the Amazonia biome. */
    private static void seed() {
        // Two indigenous lands over the same western tenth, one closed version over everything, one 2 km to the east.
        insert(BRGEO + "funai_indigenous_land", "no_ti, ds_fase_ti", "'Terra A', 'Declarada'", "-52.20 -12.10 -52.09 -12.00", null);
        insert(BRGEO + "funai_indigenous_land", "no_ti, ds_fase_ti", "'Terra B', 'Delimitada'", "-52.20 -12.10 -52.09 -12.00", null);
        insert(BRGEO + "funai_indigenous_land", "no_ti, ds_fase_ti", "'Antiga', 'Declarada'", "-52.20 -12.20 -51.90 -11.90", "now()");
        insert(BRGEO + "funai_indigenous_land", "no_ti, ds_fase_ti", "'Vizinha', 'Regularizada'", "-51.98 -12.10 -51.95 -12.00", null);
        jdbc.execute("INSERT INTO gold." + BRGEO + "funai_indigenous_land_study (no_ti, ds_fase_ti, geom) VALUES"
                + " ('Em estudo', 'Em Estudo', ST_SetSRID(ST_MakePoint(-51.96, -12.05), 4674)),"
                + " ('Longe', 'Em Estudo', ST_SetSRID(ST_MakePoint(-50, -12.05), 4674))");
        // An active embargo, a lifted one, and an active one that only has a coordinate.
        String embargo = "num_tad, ser_tad, sit_cancelado, sit_desembargo, dat_embargo";
        insert(BRGEO + "ibama_embargo", embargo, "'100', 'E', 'N', 'N', '2020-05-01'", "-52.05 -12.05 -52.04 -12.04", null);
        insert(BRGEO + "ibama_embargo", embargo, "'200', 'E', 'N', 'S', '2019-05-01'", "-52.05 -12.05 -52.00 -12.00", null);
        jdbc.execute("INSERT INTO gold." + BRGEO + "ibama_embargo (num_tad, dat_embargo, num_longitude_tad, num_latitude_tad) VALUES ('300', NULL, -52.02, -12.02)");
        // PRODES before the cut-off and the Legal Amazon product do not count.
        insert(BRGEO + "inpe_prodes_increment", "product, year", "'prodes_amazon', 2008", "-52.05 -12.05 -52.00 -12.00", null);
        insert(BRGEO + "inpe_prodes_increment", "product, year", "'prodes_legal_amz', 2015", "-52.05 -12.05 -52.00 -12.00", null);
        for (int i = 0; i < 12; i++) {
            String box = "-52.08 " + (-12.09 + i * 0.005) + " -52.07 " + (-12.087 + i * 0.005);
            insert(BRGEO + "inpe_prodes_increment", "product, year", "'prodes_amazon', 2015", box, null);
        }
        insert(BRGEO + "ibge_biome", "edition, cd_bioma, nm_bioma", "2025, 1, 'Amazônia'", "-60 -20 -50 0", null);
        insert(BRGEO + "ibge_municipality", "sigla_uf", "'MT'", "-56 -13 -51 -11", null);
        insert(BRGEO + "ibge_municipality", "sigla_uf", "'PA'", "-56 -11 -51 -9", null);
        insert(BRGEO + "inpe_deter_alert", "product, classname, view_date", "'deter_cerrado', 'DEGRADACAO', '2025-06-27'", "-55.08 -10.08 -55.07 -10.07", null);
        river("Rio Um", "Estadual", "-52.10 -12.06, -52.00 -12.06", null);
        river(null, "Estadual", "-52.05 -12.06, -52.05 -12.00", null);
        river("Mar", "Linha de Costa", "-52.10 -12.01, -52.00 -12.01", null);
        river("Versão antiga", "Estadual", "-52.10 -12.02, -52.00 -12.02", "now()");
        // Loaded, partly loaded and never loaded sources.
        jdbc.execute("INSERT INTO gold." + BRGEO + "task (source_id, partition_key, loaded_version, checked_at) VALUES"
                + " ('funai_indigenous_lands', 'limits', '2026-12-10:667', '2026-12-10 12:00Z'),"
                + " ('ibama_embargoes', 'all', 'etag', '2026-12-09 12:00Z'), ('inpe_prodes', '2015', '1:x', '2026-12-09 12:00Z'),"
                + " ('mma_conservation_units', 'all', '2026-07:MMA:x:3406', '2026-12-08 12:00Z'),"
                + " ('inpe_deter', 'deter_cerrado-MT', 'v', '2026-12-09 12:00Z'),"
                + " ('ana_hydrography', '1', 'v', '2026-12-09 12:00Z'), ('ana_hydrography', '2', NULL, NULL)");
        // Two current properties and a cancelled one; APP loaded for the state, legal reserve never loaded.
        property(1, "MT-1", "AT", "-52.10 -12.10 -52.05 -12.00");
        property(2, "MT-2", "PE", "-52.05 -12.10 -52.00 -12.00");
        property(3, "MT-3", "CA", "-52.10 -12.10 -52.00 -12.00");
        feature(1, "-52.10 -12.10 -52.09 -12.00");
        feature(2, "-52.01 -12.10 -52.00 -12.00");
        feature(3, "-52.10 -12.10 -52.00 -12.00");
        jdbc.execute("INSERT INTO gold." + CAR + "carga (uf, camada, data_publicacao, status, concluida_em) VALUES"
                + " ('MT', 'AREA_IMOVEL', '2026-11-01', 'concluida', '2026-11-03 12:00Z'), ('MT', 'APPS', '2026-11-01', 'concluida', '2026-11-03 12:00Z'), ('MT', 'RESERVA_LEGAL', '2026-11-01', 'erro', NULL)");
    }

    /** {@code box}: "west south east north". */
    private static String box(String box) {
        return "ST_Multi(ST_MakeEnvelope(" + box.replace(" ", ", ") + ", 4674))";
    }

    private static void insert(String table, String columns, String values, String box, String validTo) {
        jdbc.execute("INSERT INTO gold." + table + " (" + columns + ", geom, valid_to) VALUES (" + values + ", " + box(box) + ", " + validTo + ")");
    }

    private static void river(String name, String domain, String line, String validTo) {
        jdbc.update("INSERT INTO gold." + BRGEO + "ana_river_segment (noriocomp, dedominial, geom, valid_to) VALUES (?, ?,"
                + " ST_Multi(ST_GeomFromText('LINESTRING(" + line + ")', 4674)), " + validTo + ")", name, domain);
    }

    private static void property(long id, String code, String status, String box) {
        jdbc.execute("INSERT INTO gold." + CAR + "imovel_geometria (id, imovel_id, geom) VALUES (" + id + ", " + id + ", " + box(box) + ")");
        jdbc.update("INSERT INTO gold." + CAR + "imovel_versao (imovel_id, cod_imovel, geometria_id, ind_status) VALUES (?, ?, ?, ?)", id, code, id, status);
    }

    private static void feature(long property, String box) {
        jdbc.execute("INSERT INTO gold." + CAR + "feicao (imovel_id, camada, geom) VALUES (" + property + ", 'APPS', " + box(box) + ")");
    }

    @AfterAll
    static void dropTables() {
        if (created) for (String table : TABLES.keySet()) jdbc.execute("DROP TABLE IF EXISTS gold." + table);
        if (dataSource != null) dataSource.close();
    }

    private static Map<String, Object> run(double west, double south, double east, double north) {
        List<List<Double>> ring = List.of(List.of(west, south), List.of(east, south), List.of(east, north), List.of(west, north), List.of(west, south));
        Map<String, Object> out = block.execute(Map.of("geometry", Map.of("type", "Polygon", "coordinates", List.of(ring))), null);
        assertEquals(block.definition().outputs().stream().map(BlockPort::name).collect(Collectors.toSet()), new HashSet<>(out.keySet()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> out, String key) {
        return (List<Map<String, Object>>) out.get(key);
    }

    private static Map<String, Object> base(Map<String, Object> out, String code) {
        return list(out, "bases").stream().filter(b -> code.equals(b.get("code"))).findFirst().orElseThrow();
    }

    private static double number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).doubleValue();
    }

    @Test
    void measuresEachBaseOnceAndOnlyWhatIsInEffect() {
        Map<String, Object> out = run(-52.10, -12.10, -52.00, -12.00);

        Map<String, Object> lands = base(out, "TI");
        assertEquals(2, lands.get("count"));
        assertEquals(10.0, number(lands, "percent"), 0.05, "the same land in two records counts once");
        assertEquals("2026-12-10", lands.get("reference"));

        Map<String, Object> embargoes = base(out, "EMBARGO");
        assertEquals(2, embargoes.get("count"), "the lifted term stays out, the one with only a coordinate counts");
        assertEquals(1.0, number(embargoes, "percent"), 0.02);

        assertEquals(12, base(out, "PRODES").get("count"));
        Map<String, Object> app = base(out, "APPS");
        assertEquals(2, app.get("count"), "both current properties, not the cancelled one");
        assertEquals(20.0, number(app, "percent"), 0.05);
        assertEquals("2026-11-01", app.get("reference"));
    }

    @Test
    void neverCallsAMissingBaseConclusive() {
        Map<String, Object> out = run(-52.10, -12.10, -52.00, -12.00);
        assertEquals("loaded", base(out, "UC").get("status"));
        assertEquals(false, base(out, "UC").get("hasOverlap"));
        assertEquals("2026-07", base(out, "UC").get("reference"));
        assertEquals("not_loaded", base(out, "QUILOMBOLA").get("status"));
        assertEquals("not_monitored", base(out, "DETER").get("status"), "only the Cerrado product is loaded, and the area is in Amazonia");
        assertEquals("not_loaded", base(out, "RESERVA_LEGAL").get("status"), "a failed load is not a load");
        assertEquals("partial", ((Map<?, ?>) out.get("rivers")).get("status"));

        assertEquals(Map.of("embargoes", true, "prodes", true, "deter", true, "cropProduction", false, "cropProgress", false, "zarc", false, "soil", false,
                "protectedAreas", false), out.get("loaded"));

        Map<String, Object> elsewhere = run(-55.10, -12.10, -55.00, -12.00);
        assertEquals("no_property", base(elsewhere, "APPS").get("status"));
        assertTrue(list(elsewhere, "checks").isEmpty() && list(elsewhere, "nearby").isEmpty());
        Map<String, Object> para = run(-55.10, -10.10, -55.00, -10.00);
        assertEquals("not_loaded", base(para, "APPS").get("status"), "the CAR of PA was never loaded");
        assertEquals(List.of("Degradação"), list(para, "checks").stream().map(c -> c.get("name")).toList(), "a DETER alert is a point to check");
        assertEquals("partial", base(run(-55.10, -11.05, -55.00, -10.95), "APPS").get("status"), "only one of the two states is loaded");
    }

    @Test
    void numbersTheChecksInsideTheAreaAndListsTheNeighbours() {
        Map<String, Object> out = run(-52.10, -12.10, -52.00, -12.00);
        List<Map<String, Object>> checks = list(out, "checks");
        assertEquals(2 + 2 + 10, checks.size());
        assertEquals(16, out.get("checkCount"));
        assertEquals(true, out.get("checksTruncated"));
        List<Integer> numbers = new ArrayList<>();
        for (Map<String, Object> check : checks) {
            numbers.add((Integer) check.get("number"));
            assertTrue(number(check, "lon") >= -52.10 && number(check, "lon") <= -52.00 && number(check, "lat") >= -12.10 && number(check, "lat") <= -12.00,
                    check.toString());
        }
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 14).boxed().toList(), numbers);
        Map<String, Object> point = checks.stream().filter(c -> "Termo 300".equals(c.get("name"))).findFirst().orElseThrow();
        assertNull(point.get("overlapHa"));
        assertNull(point.get("detail"));

        List<Map<String, Object>> nearby = list(out, "nearby");
        assertEquals(List.of("Vizinha", "Em estudo"), nearby.stream().map(n -> n.get("name")).toList());
        assertEquals(2.18, number(nearby.get(0), "distanceKm"), 0.03);
        assertEquals(true, nearby.get(1).get("onlyPoint"));
    }

    @Test
    void measuresRiversWithoutTheCoastAndDrawsBothMaps() {
        Map<String, Object> out = run(-52.10, -12.10, -52.00, -12.00);
        @SuppressWarnings("unchecked") Map<String, Object> rivers = (Map<String, Object>) out.get("rivers");
        List<Map<String, Object>> items = list(rivers, "items");
        assertEquals(2, items.size());
        assertEquals("Rio Um", items.get(0).get("name"));
        assertEquals(10.89, number(items.get(0), "lengthKm"), 0.05);
        assertNull(items.get(1).get("name"));
        for (String map : List.of("restrictionsMap", "waterMap")) {
            assertTrue(((String) out.get(map)).startsWith("data:image/png;base64,"), map);
        }
        assertFalse(list(out, "restrictionsLegend").stream().anyMatch(l -> "Territórios quilombolas".equals(l.get("name"))));
        assertEquals(List.of("APP declarada", "Cursos d'água (ANA)"), list(out, "waterLegend").stream().map(l -> l.get("name")).toList());
    }
}
