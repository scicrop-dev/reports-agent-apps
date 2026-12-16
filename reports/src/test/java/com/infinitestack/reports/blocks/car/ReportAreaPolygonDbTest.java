package com.infinitestack.reports.blocks.car;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.infinitestack.reports.blocks.gis.GisAreas;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The polygon of report-area gives the same area on PostGIS and on Oracle Spatial. Reads no table;
 * runs only with REPORTS_TEST_DB_URL (+ _USER, _PASSWORD), on either database.
 */
class ReportAreaPolygonDbTest {

    static HikariDataSource dataSource;
    static BlockQueries queries;
    static ReportAreaBlock block;

    @BeforeAll
    static void connect() {
        String url = System.getenv("REPORTS_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "REPORTS_TEST_DB_URL not set");
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(System.getenv().getOrDefault("REPORTS_TEST_DB_USER", "postgres"));
        dataSource.setPassword(System.getenv().getOrDefault("REPORTS_TEST_DB_PASSWORD", ""));
        dataSource.setMaximumPoolSize(2);
        boolean oracle = url.startsWith("jdbc:oracle:");
        queries = new BlockQueries(dataSource, oracle);
        if (!oracle) queries.jdbc().execute("CREATE EXTENSION IF NOT EXISTS postgis");
        block = new ReportAreaBlock(queries, new GisAreas(queries));
    }

    @AfterAll
    static void close() {
        if (dataSource != null) dataSource.close();
    }

    private static Map<String, Object> area(String type, String coordinates) throws Exception {
        Map<?, ?> geometry = new ObjectMapper().readValue("{\"type\":\"" + type + "\",\"coordinates\":" + coordinates + "}", Map.class);
        Map<String, Object> out = block.execute(Map.of("geometry", geometry), null);
        for (BlockPort port : block.definition().outputs()) {
            if (port.required()) assertTrue(out.get(port.name()) != null, port.name());
            port.type().coerce(out.get(port.name()));
        }
        return out;
    }

    private static double hectares(Map<String, Object> out) {
        return ((Number) out.get("areaHa")).doubleValue();
    }

    @Test
    void measuresAPolygon() throws Exception {
        Map<String, Object> box = area("Polygon", "[[[-52.20,-12.70],[-52.10,-12.70],[-52.10,-12.65],[-52.20,-12.65],[-52.20,-12.70]]]");
        assertEquals(6010, hectares(box), 10);
        assertEquals(Map.of("minLon", -52.2, "minLat", -12.7, "maxLon", -52.1, "maxLat", -12.65), box.get("bbox"));
        assertEquals(5, box.get("vertices"));
        assertEquals(Map.of("type", "name", "properties", Map.of("name", "EPSG:4674")), ((Map<?, ?>) box.get("geometry")).get("crs"));
        double lat = ((Number) box.get("centroidLat")).doubleValue();
        double lon = ((Number) box.get("centroidLon")).doubleValue();
        assertTrue(lat > -12.7 && lat < -12.65 && lon > -52.2 && lon < -52.1, "strictly inside: " + lat + ", " + lon);
    }

    @Test
    void leavesTheHoleOutAndRepairsTheRest() throws Exception {
        double full = hectares(area("Polygon", "[[[0,0],[0.1,0],[0.1,0.1],[0,0.1],[0,0]]]"));
        double withHole = hectares(area("Polygon", "[[[0,0],[0.1,0],[0.1,0.1],[0,0.1],[0,0]],[[0.04,0.04],[0.06,0.04],[0.06,0.06],[0.04,0.06],[0.04,0.04]]]"));
        assertEquals(full * 0.96, withHole, full * 0.001);
        // A bow tie is two triangles, half of the box
        assertEquals(full / 2, hectares(area("Polygon", "[[[0,0],[0.1,0.1],[0.1,0],[0,0.1],[0,0]]]")), full * 0.001);
        // Two parts that overlap by half count once
        assertEquals(full * 1.5, hectares(area("MultiPolygon",
                "[[[[0,0],[0.1,0],[0.1,0.1],[0,0.1],[0,0]]],[[[0.05,0],[0.15,0],[0.15,0.1],[0.05,0.1],[0.05,0]]]]")), full * 0.001);
    }

    /** The edges of the two overlap along the same parallels: Oracle's RECTIFY_GEOMETRY, on both at once, drops what they share. */
    @Test
    void countsOnceWhatTwoPolygonsShare() throws Exception {
        double first = hectares(area("Polygon", "[[[-52.21,-12.64],[-52.17,-12.64],[-52.17,-12.61],[-52.21,-12.61],[-52.21,-12.64]]]"));
        assertEquals(first * 1.5, hectares(area("MultiPolygon", "[[[[-52.21,-12.64],[-52.17,-12.64],[-52.17,-12.61],[-52.21,-12.61],[-52.21,-12.64]]],"
                + "[[[-52.19,-12.64],[-52.15,-12.64],[-52.15,-12.61],[-52.19,-12.61],[-52.19,-12.64]]]]")), first * 0.001);
    }

    @Test
    void refusesWhatIsNotAnArea() {
        assertThrows(IllegalArgumentException.class, () -> area("Point", "[-52.2,-12.7]"));
        assertThrows(IllegalArgumentException.class, () -> area("Polygon", "[[[500000,8000000],[500100,8000000],[500100,8000100],[500000,8000000]]]"));
        if (queries.isOracle()) assertThrows(IllegalArgumentException.class, () -> block.execute(Map.of("gisDataset", "1"), null));
    }
}
