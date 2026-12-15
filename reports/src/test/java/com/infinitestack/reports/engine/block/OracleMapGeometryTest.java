package com.infinitestack.reports.engine.block;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

class OracleMapGeometryTest {

    /** A 10 x 10 square without the 6 x 6 square in its middle, with one almost aligned vertex. */
    private static Map<String, Object> ring() {
        return OracleGeometry.geoJson(2, new double[] {1, 1003, 1, 13, 2003, 1},
                new double[] {0, 0, 5, 0.01, 10, 0, 10, 10, 0, 10, 0, 0, 2, 2, 2, 8, 8, 8, 8, 2, 2, 2});
    }

    @Test
    void thePointIsInsideEvenWhenTheMiddleIsAHole() {
        assertArrayEquals(new double[] {1, 5}, OracleMapGeometry.pointInside(ring()), 1e-9);
    }

    @Test
    void theBoxHasEveryVertex() {
        assertArrayEquals(new double[] {0, 0, 10, 10}, OracleMapGeometry.bounds(ring()), 1e-9);
    }

    @Test
    void simplifyingKeepsTheCornersAndNeverCollapsesARing() {
        assertEquals("{\"type\":\"MultiPolygon\",\"coordinates\":[[[[0.0,0.0],[10.0,0.0],[10.0,10.0],[0.0,10.0],[0.0,0.0]],"
                + "[[2.0,2.0],[2.0,8.0],[8.0,8.0],[8.0,2.0],[2.0,2.0]]]]}", OracleMapGeometry.polygons(ring(), 0.1));
        assertEquals(6, OracleMapGeometry.polygons(ring(), 100).split("\\],\\[\\[")[0].split("\\],\\[").length, "smaller than a pixel: the ring stays whole");
        double[][] line = {{0, 0}, {1, 0.001}, {2, 0}, {3, 1}};
        assertArrayEquals(new double[][] {{0, 0}, {2, 0}, {3, 1}}, OracleMapGeometry.simplify(line, 0.01));
    }
}
