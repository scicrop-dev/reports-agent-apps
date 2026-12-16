package com.infinitestack.reports.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.infinitestack.reports.blocks.brgeo.BrGeoBiomesBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoCropProductionBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoCropProgressBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoDeterAlertsBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoEmbargoesBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoMunicipalitiesBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoProdesBlock;
import com.infinitestack.reports.blocks.brgeo.BrGeoZarcRiskBlock;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.ReportBlock;
import com.infinitestack.reports.support.AgentAppTestTables;

/**
 * The SQL of the BR Geo municipality, biome, embargo, DETER, PRODES, PAM, ZARC and CONAB Blocks against
 * synthetic tables in a disposable PostGIS or Oracle, with the same assertions
 * ({@link AgentAppTestTables}). Runs only with REPORTS_TEST_DB_URL.
 */
class BrGeoSyntheticDbTest {

    static AgentAppTestTables tables;
    static JdbcTemplate jdbc;
    static BlockQueries queries;

    @BeforeAll
    static void createTables() throws Exception {
        tables = AgentAppTestTables.create("br_geo_agent_app_", "ibge_municipality", "ibge_biome", "ibama_embargo", "ibama_embargo_decision", "inpe_deter_alert",
                "inpe_prodes_increment", "ibge_pam_value", "ibge_pam_product", "zarc_risk", "conab_crop_progress");
        jdbc = tables.jdbc();
        queries = tables.queries();
        municipality(2025, "1200401", "Rio Branco", "AC", -69.0, -11.0, -67.9925, -9.0, null);
        municipality(2025, "1200450", "Senador Guiomard", "AC", -67.9925, -11.0, -67.0, -9.0, null);
        municipality(2024, "1200401", "Old grid", "AC", -69.0, -11.0, -67.0, -9.0, null);
        municipality(2025, "1200401", "Closed version", "AC", -69.0, -11.0, -67.0, -9.0, LocalDate.parse("2026-01-01"));
        String biome = "INSERT INTO gold.br_geo_agent_app_ibge_biome (edition, cd_bioma, nm_bioma, geom) VALUES (2025, ?, ?, " + BOX + ")";
        jdbc.update(biome, 1, "Amazônia", -74, -16, -60, 5);
        jdbc.update(biome, 3, "Cerrado", -60, -16, -45, 5);
        jdbc.update(biome, 4, "Mata Atlântica", -45, -30, -35, -16);
    }

    static final String BOX = "ST_Multi(ST_MakeEnvelope(?, ?, ?, ?, 4674))";

    static void municipality(int edition, String cdMun, String name, String uf, double w, double s, double e, double n, LocalDate validTo) {
        jdbc.update("INSERT INTO gold.br_geo_agent_app_ibge_municipality (edition, cd_mun, nm_mun, cd_uf, sigla_uf, geom, valid_to)"
                + " VALUES (?, ?, ?, '12', ?, " + BOX + ", ?)", edition, cdMun, name, uf, w, s, e, n,
                validTo == null ? new org.springframework.jdbc.core.SqlParameterValue(java.sql.Types.TIMESTAMP, null) : java.sql.Timestamp.valueOf(validTo.atStartOfDay()));
    }

    @AfterAll
    static void dropTables() {
        if (tables != null) tables.close();
    }

    static Map<String, Object> run(ReportBlock block, Map<String, Object> inputs) throws Exception {
        tables.checkRequirements(block.definition());
        Map<String, Object> out = block.execute(inputs, null);
        for (BlockPort port : block.definition().outputs()) {
            Object value = out.get(port.name());
            if (port.required()) assertNotNull(value, block.definition().id() + "." + port.name());
            port.type().coerce(value);
        }
        assertEquals(block.definition().outputs().size(), out.size(), "only declared outputs");
        return out;
    }

    static Map<String, Object> box(double west, double south, double east, double north) {
        return Map.of("type", "Polygon", "coordinates", List.of(List.of(List.of(west, south), List.of(east, south),
                List.of(east, north), List.of(west, north), List.of(west, south))));
    }

    /** About 1.1 x 1.1 km near Rio Branco, 75% in it. */
    static final Map<String, Object> AREA = box(-68.0, -10.0, -67.99, -9.99);
    static final Map<String, Object> FAR = box(-30.0, -20.0, -29.99, -19.99);

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }

    static double num(Object value) {
        return ((Number) value).doubleValue();
    }

    // ---------------------------------------------------------------- municipalities and biomes

    @Test
    void municipalitiesOfTheCurrentGridLargestShareFirst() throws Exception {
        BrGeoMunicipalitiesBlock block = new BrGeoMunicipalitiesBlock(queries);
        Map<String, Object> out = run(block, Map.of("geometry", AREA));
        assertEquals(2, out.get("count"));
        assertEquals(1200401L, out.get("mainIbgeCode"));
        assertEquals("AC", out.get("mainUf"));
        assertEquals(2025, out.get("edition"));
        List<Map<String, Object>> rows = list(out.get("municipalities"));
        assertEquals(List.of("Rio Branco", "Senador Guiomard"), rows.stream().map(r -> r.get("name")).toList());
        assertEquals(75.0, num(rows.get(0).get("percentOfArea")), 0.1);
        assertEquals(121.2, num(out.get("areaHa")), 0.5);

        Map<String, Object> far = run(block, Map.of("geometry", FAR));
        assertEquals(0, far.get("count"));
        assertNull(far.get("main"));
        assertEquals(2025, far.get("edition"), "the edition is there even when nothing is touched");
        assertTrue(num(far.get("areaHa")) > 100);
    }

    @Test
    void biomesOfAnAreaOnTheBorder() throws Exception {
        Map<String, Object> out = run(new BrGeoBiomesBlock(queries), Map.of("geometry", box(-60.02, -10.0, -59.99, -9.99)));
        assertEquals(2, out.get("count"));
        assertEquals("Amazônia", out.get("mainBiome"));
        assertEquals(66.7, num(list(out.get("biomes")).get(0).get("percentOfArea")), 0.1);
        assertEquals(2025, out.get("edition"));
    }

    // ---------------------------------------------------------------- embargoes

    @Test
    void embargoesByPolygonAndByCoordinate() throws Exception {
        String insert = "INSERT INTO gold.br_geo_agent_app_ibama_embargo (term_key, seq_tad, num_tad, ser_tad, sit_cancelado, sit_desembargo,"
                + " dat_embargo, qtd_area_embargada, num_longitude_tad, num_latitude_tad, uf, geom) VALUES (?, ?, ?, 'E', ?, ?, ?, ?, ?, ?, 'AC', ";
        java.sql.Timestamp day = java.sql.Timestamp.valueOf("2020-05-01 13:45:00");
        java.sql.Timestamp later = java.sql.Timestamp.valueOf("2021-06-02 23:30:00");
        // half of the area, active; all of it, lifted; only a coordinate inside; only a coordinate outside
        jdbc.update(insert + BOX + ")", "a", 1, "100", "N", "N", day, 60.5, -67.9975, -9.995, -68.0, -10.0, -67.995, -9.99);
        jdbc.update(insert + BOX + ")", "b", 2, "200", "N", "S", day, 500, -67.9975, -9.995, -68.1, -10.1, -67.9, -9.9);
        jdbc.update(insert + "NULL)", "c", 3, "300", "N", "N", later, null, -67.993, -9.993);
        jdbc.update(insert + "NULL)", "d", 4, "400", "N", "N", later, 10, -67.98, -9.993);
        String decision = "INSERT INTO gold.br_geo_agent_app_ibama_embargo_decision (seq_decisao_judicial, seq_tad, sit_cancelado) VALUES (?, ?, ?)";
        jdbc.update(decision, 1, 1, "N");
        jdbc.update(decision, 2, 1, null);
        jdbc.update(decision, 3, 1, "S");

        BrGeoEmbargoesBlock block = new BrGeoEmbargoesBlock(queries);
        Map<String, Object> out = run(block, Map.of("geometry", AREA, "includeInactive", false));
        assertEquals(2, out.get("count"));
        assertEquals(2, out.get("activeCount"));
        assertEquals("2021-06-02", out.get("lastEmbargoAt"));
        List<Map<String, Object>> rows = list(out.get("embargoes"));
        assertEquals("point", rows.get(0).get("matchedBy"));
        assertNull(rows.get(0).get("overlapHa"));
        assertEquals("polygon", rows.get(1).get("matchedBy"));
        assertEquals(60.6, num(rows.get(1).get("overlapHa")), 0.3);
        assertEquals(60.6, num(out.get("activeOverlapHa")), 0.3);
        assertTrue(rows.get(1).containsValue(60.5), "the embargoed area is a number: " + rows.get(1));
        assertTrue(rows.get(1).containsValue("2020-05-01"), rows.get(1).toString());
        assertTrue(rows.get(1).values().stream().anyMatch(v -> v instanceof Number n && n.doubleValue() == 2), "two decisions in effect: " + rows.get(1));

        Map<String, Object> all = run(block, Map.of("geometry", AREA));
        assertEquals(3, all.get("count"));
        assertEquals(0, run(block, Map.of("geometry", FAR)).get("count"));
    }

    // ---------------------------------------------------------------- DETER and PRODES

    @Test
    void deterAlertsInThePeriodAndWhetherTheBiomeIsMonitored() throws Exception {
        String insert = "INSERT INTO gold.br_geo_agent_app_inpe_deter_alert (product, gid, uf, alert_key, classname, view_date, satellite, geom)"
                + " VALUES ('deter_amz', 'g', 'AC', ?, ?, ?, 'CBERS-4', " + BOX + ")";
        jdbc.update(insert, "1", "DESMATAMENTO_CR", java.sql.Date.valueOf("2026-03-10"), -68.0, -10.0, -67.995, -9.99);
        jdbc.update(insert, "2", "CICATRIZ_DE_QUEIMADA", java.sql.Date.valueOf("2026-03-10"), -68.0, -10.0, -67.9975, -9.99);
        jdbc.update(insert, "3", "DEGRADACAO", java.sql.Date.valueOf("2024-08-01"), -68.1, -10.1, -67.9, -9.9);
        jdbc.update(insert, "4", "DEGRADACAO", java.sql.Date.valueOf("2026-08-01"), -50, -10, -49, -9);

        BrGeoDeterAlertsBlock block = new BrGeoDeterAlertsBlock(queries);
        Map<String, Object> out = run(block, Map.of("geometry", AREA));
        assertEquals(3, out.get("count"));
        assertEquals("2026-03-10", out.get("lastAlertDate"));
        assertEquals(true, out.get("monitored"));
        assertEquals(121.2 * 1.75, num(out.get("totalOverlapHa")), 1);
        assertTrue(list(out.get("alerts")).get(0).containsValue("CICATRIZ_DE_QUEIMADA"), "same day: by class");
        assertEquals(2, run(block, Map.of("geometry", AREA, "dateFrom", "2026-03-10")).get("count"));
        assertEquals(1, run(block, Map.of("geometry", AREA, "dateTo", "2026-03-09")).get("count"));

        Map<String, Object> cerrado = run(block, Map.of("geometry", box(-55.0, -10.0, -54.99, -9.99)));
        assertEquals(0, cerrado.get("count"));
        assertEquals(false, cerrado.get("monitored"), "DETER Cerrado was never loaded");
        assertEquals(false, run(block, Map.of("geometry", FAR)).get("monitored"));
    }

    @Test
    void prodesByYearWithoutTheLegalAmazonProduct() throws Exception {
        String insert = "INSERT INTO gold.br_geo_agent_app_inpe_prodes_increment (product, uuid, year, geom) VALUES (?, ?, ?, " + BOX + ")";
        jdbc.update(insert, "prodes_amazon", "1", 2008, -68.0, -10.0, -67.995, -9.99);
        jdbc.update(insert, "prodes_amazon", "2", 2020, -68.0, -10.0, -67.9975, -9.99);
        jdbc.update(insert, "prodes_amazon", "3", 2020, -67.9925, -10.0, -67.9, -9.99);
        jdbc.update(insert, "prodes_legal_amz", "4", 2020, -68.0, -10.0, -67.9, -9.9);
        jdbc.update(insert, "prodes_amazon", "5", 2023, -60.0, -10.0, -59.9, -9.9);

        BrGeoProdesBlock block = new BrGeoProdesBlock(queries);
        Map<String, Object> out = run(block, Map.of("geometry", AREA));
        assertEquals(2, out.get("count"));
        assertEquals(2020, num(out.get("lastYear")));
        assertEquals(true, out.get("monitored"));
        assertEquals(121.2, num(out.get("maxDeforestedHa")), 1);
        Map<String, Object> recent = run(block, Map.of("geometry", AREA, "yearFrom", 2009));
        assertEquals(1, recent.get("count"));
        assertEquals(60.6, num(recent.get("maxDeforestedHa")), 0.5);
        assertTrue(out.get("coverage").toString().contains("2023"), "the last year loaded: " + out.get("coverage"));
    }

    // ---------------------------------------------------------------- PAM

    @Test
    void cropProductionOfTheLatestYearLargestHarvestFirst() throws Exception {
        String product = "INSERT INTO gold.br_geo_agent_app_ibge_pam_product (table_id, classification_id, product_id, name) VALUES (5457, 782, ?, ?)";
        jdbc.update(product, 0, "Total");
        jdbc.update(product, 40124, "Soja (em grão)");
        jdbc.update(product, 40122, "Milho (em grão)");
        String value = "INSERT INTO gold.br_geo_agent_app_ibge_pam_value (table_id, year, cd_uf, cd_mun, variable_id, product_id, value, value_flag, unit)"
                + " VALUES (5457, ?, '12', '1200401', ?, ?, ?, ?, ?)";
        for (int year : new int[] {2023, 2024}) {
            jdbc.update(value, year, 216, 40124, 90.0, null, "Hectares");
            jdbc.update(value, year, 216, 40122, 120.5, null, "Hectares");
            jdbc.update(value, year, 214, 40122, 300.0, null, "Toneladas");
            jdbc.update(value, year, 215, 40122, null, "X", "Mil Reais");
            jdbc.update(value, year, 215, 40124, 500.0, null, "Mil Reais");
            jdbc.update(value, year, 216, 0, 210.5, null, "Hectares");
            jdbc.update(value, year, 215, 0, 500.0, null, "Mil Reais");
        }
        BrGeoCropProductionBlock block = new BrGeoCropProductionBlock(queries);
        Map<String, Object> out = run(block, Map.of("municipalityIbge", 1200401));
        assertEquals(2024, num(out.get("year")));
        assertEquals(2, out.get("count"));
        assertEquals(210.5, num(out.get("totalHarvestedHa")));
        assertEquals(500.0, num(out.get("totalValueThousandBrl")));
        assertTrue(list(out.get("crops")).get(0).containsValue("Milho (em grão)"));
        assertEquals(2023, num(run(block, Map.of("municipalityIbge", 1200401, "year", 2023, "limit", 1)).get("year")));
        assertEquals(0, run(block, Map.of("municipalityIbge", 5107800)).get("count"));
    }

    static String riskArray(int value, int... periods) {
        int[] risk = new int[36];
        for (int p : periods) risk[p - 1] = value;
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < 36; i++) out.append(i == 0 ? "" : ",").append(risk[i]);
        return out.append("}").toString();
    }

    // ---------------------------------------------------------------- ZARC

    @Test
    void zarcTakesTheLatestSeasonOfTheCropInTheMunicipality() throws Exception {
        String insert = "INSERT INTO gold.br_geo_agent_app_zarc_risk (season, crop, cropping_system, climate_type, uf, ordinance,"
                + " ordinance_date, cd_mun, municipality, cultivar_group, soil, risk) VALUES (?, ?, 'Sequeiro', 'Não se aplica', ?, ?, ?, ?, ?, ?, ?, ?::smallint[])";
        // Soja in Rio Branco: 2025/2026 and 2026/2027; the window crosses the turn of the year
        jdbc.update(insert, "2025/2026", "Soja", "AC", "100", java.sql.Date.valueOf("2025-07-01"), "1200401", "Rio Branco", "Grupo I", "AD3",
                riskArray(20, 30, 31));
        jdbc.update(insert, "2026/2027", "Soja", "AC", "193", java.sql.Date.valueOf("2026-07-03"), "1200401", "Rio Branco", "Grupo I", "AD3",
                riskArray(20, 29, 30, 31, 32, 33, 34, 35, 36, 1, 2).replaceFirst("((?:\\d+,){32})20", "$130"));
        jdbc.update(insert, "2026/2027", "Soja", "AC", "193", java.sql.Date.valueOf("2026-07-03"), "1200401", "Rio Branco", "Grupo I", "AD1",
                riskArray(0));
        jdbc.update(insert, "2026/2027", "Soja", "AC", "193", java.sql.Date.valueOf("2026-07-03"), "1200302", "Xapuri", "Grupo I", "AD3",
                riskArray(30, 30));
        jdbc.update(insert, "2026/2027", "Milho 2ª safra", "MT", "201", java.sql.Date.valueOf("2026-07-10"), "5107065", "Querência", "Grupo II", "AD4",
                riskArray(20, 3, 4, 5));

        BrGeoZarcRiskBlock block = new BrGeoZarcRiskBlock(queries);
        Map<String, Object> out = run(block, Map.of("municipalityIbge", 1200401, "crop", "SOJA"));
        assertEquals(true, out.get("found"));
        assertEquals("2026/2027", out.get("season"));
        assertEquals("193", out.get("ordinance"));
        assertEquals("2026-07-03", out.get("ordinanceDate"));
        assertEquals(2, out.get("count"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("rows");
        Map<String, Object> ad3 = rows.stream().filter(r -> "AD3".equals(r.get("soil"))).findFirst().orElseThrow();
        assertEquals(10, ad3.get("indicatedPeriods"));
        assertEquals(20, ad3.get("lowestRisk"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> windows = (List<Map<String, Object>>) ad3.get("windows");
        assertEquals(List.of("11/10 a 20/11 (20%)", "21/11 a 30/11 (30%)", "01/12 a 20/01 (20%)"),
                windows.stream().map(w -> w.get("label")).toList());
        Map<String, Object> ad1 = rows.stream().filter(r -> "AD1".equals(r.get("soil"))).findFirst().orElseThrow();
        assertEquals(List.of(), ad1.get("windows"));
        assertEquals(36, ((List<?>) out.get("periods")).size());
        assertTrue(((List<?>) out.get("availableCrops")).contains("Milho 2ª safra"));

        Map<String, Object> older = run(block, Map.of("municipalityIbge", 1200401, "crop", "soja", "season", "2025/2026"));
        assertEquals("100", older.get("ordinance"));

        Map<String, Object> milho = run(block, Map.of("municipalityIbge", 5107065, "crop", "milho 2a safra"));
        assertEquals(true, milho.get("found"), String.valueOf(milho.get("message")));
        assertEquals("MT", milho.get("uf"));

        Map<String, Object> soil = run(block, Map.of("municipalityIbge", 1200401, "crop", "Soja", "soil", "ad1"));
        assertEquals(1, soil.get("count"));

        Map<String, Object> unknown = run(block, Map.of("municipalityIbge", 1200401, "crop", "Café"));
        assertEquals(false, unknown.get("found"));
        assertTrue(((String) unknown.get("message")).contains("no crop 'Café'"), (String) unknown.get("message"));

        Map<String, Object> elsewhere = run(block, Map.of("municipalityIbge", 1100205, "crop", "Soja"));
        assertEquals(false, elsewhere.get("found"));
        assertEquals("RO", elsewhere.get("uf"));
    }

    // ---------------------------------------------------------------- CONAB

    @Test
    void conabKeepsTheNewestWeekOfEachCropInTheState() throws Exception {
        String insert = "INSERT INTO gold.br_geo_agent_app_conab_crop_progress (crop, season, operation, state, measure, week_end, pct_done,"
                + " source_week, source_page) VALUES (?, ?, ?, ?, ?, ?, ?, ?, '/page')";
        LocalDate week = LocalDate.parse("2026-10-24");
        jdbc.update(insert, "Soja", "2026/27", "sowing", "Mato Grosso", "pct_done", java.sql.Date.valueOf(week), 0.452, java.sql.Date.valueOf(week));
        jdbc.update(insert, "Soja", "2026/27", "sowing", "Mato Grosso", "pct_done", java.sql.Date.valueOf(week.minusDays(7)), 0.301, java.sql.Date.valueOf(week));
        jdbc.update(insert, "Soja", "2026/27", "sowing", "Mato Grosso", "pct_done", java.sql.Date.valueOf(week.minusDays(364)), 0.55, java.sql.Date.valueOf(week));
        jdbc.update(insert, "Soja", "2026/27", "sowing", "Mato Grosso", "avg_5y", java.sql.Date.valueOf(week), 0.4, java.sql.Date.valueOf(week));
        // an old harvest, finished months ago: dropped by maxAgeDays
        jdbc.update(insert, "Milho 2ª safra", "2025/26", "harvest", "Mato Grosso", "pct_done", java.sql.Date.valueOf("2026-07-25"), 1.0,
                java.sql.Date.valueOf("2026-07-25"));
        jdbc.update(insert, "Soja", "2026/27", "sowing", "Paraná", "pct_done", java.sql.Date.valueOf(week), 0.7, java.sql.Date.valueOf(week));

        BrGeoCropProgressBlock block = new BrGeoCropProgressBlock(queries);
        Map<String, Object> out = run(block, Map.of("uf", "mt"));
        assertEquals(true, out.get("found"));
        assertEquals("Mato Grosso", out.get("state"));
        assertEquals("2026-10-24", out.get("latestWeekEnd"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) out.get("items");
        assertEquals(1, items.size());
        Map<String, Object> soja = items.get(0);
        assertEquals("Semeadura", soja.get("operationLabel"));
        assertEquals(45.2, soja.get("pctDone"));
        assertEquals(30.1, soja.get("previousWeekPct"));
        assertEquals(15.1, soja.get("weekChangePoints"));
        assertEquals(55.0, soja.get("lastYearPct"));
        assertEquals(40.0, soja.get("avg5yPct"));
        assertEquals(5.2, soja.get("vsAvg5yPoints"));
        assertEquals(2, ((List<?>) soja.get("series")).size(), "last year's point is not part of this campaign");

        Map<String, Object> withHarvest = run(block, Map.of("uf", "Mato Grosso", "maxAgeDays", 200));
        assertEquals(2, withHarvest.get("count"));

        Map<String, Object> none = run(block, Map.of("uf", "AC"));
        assertEquals(false, none.get("found"));
        assertEquals(List.of("Mato Grosso", "Paraná"), none.get("availableStates"));
    }
}
