package com.infinitestack.reports.engine.block;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class OracleGeometryTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static Object json(String text) throws Exception {
        return JSON.readValue(text.replace('\'', '"'), Map.class);
    }

    @Test
    void orientsAndClosesTheRings() throws Exception {
        // A clockwise outer ring left open, and a counterclockwise hole: both are the wrong way for Oracle
        OracleGeometry.Shape shape = OracleGeometry.shape(json("{'type':'Polygon','coordinates':"
                + "[[[0,0],[0,9],[9,9],[9,0]],[[1,1],[2,1],[2,2],[1,2],[1,1]]]}"));
        assertEquals(1, shape.polygons());
        assertArrayEquals(new int[] {1, 1003, 1, 11, 2003, 1}, shape.elements());
        assertArrayEquals(new double[] {0, 0, 9, 0, 9, 9, 0, 9, 0, 0, 1, 1, 1, 2, 2, 2, 2, 1, 1, 1}, shape.ordinates());
    }

    @Test
    void keepsOnlyThePolygons() throws Exception {
        String triangle = "[[[0,0],[1,0],[1,1],[0,0]]]";
        OracleGeometry.Shape shape = OracleGeometry.shape(json("{'type':'FeatureCollection','features':[{'type':'Feature','geometry':"
                + "{'type':'GeometryCollection','geometries':[{'type':'Point','coordinates':[5,5]},{'type':'Polygon','coordinates':" + triangle
                + "}]}},{'type':'Feature','geometry':{'type':'MultiPolygon','coordinates':[" + triangle + "]}}]}"));
        assertEquals(2, shape.polygons());
        assertThrows(IllegalArgumentException.class, () -> OracleGeometry.shape(json("{'type':'Point','coordinates':[5,5]}")));
        assertThrows(IllegalArgumentException.class, () -> OracleGeometry.shape(json(
                "{'type':'Polygon','coordinates':[[[500000,1],[500001,1],[500001,2],[500000,1]]]}")));
    }

    @Test
    void readsPolygonsHolesAndRectangles() throws Exception {
        double[] ordinates = {0, 0, 9, 0, 9, 9, 0, 9, 0, 0, 1, 1, 2.12345678, 2, 20, 20, 30, 30};
        Map<String, Object> out = OracleGeometry.geoJson(2, new double[] {1, 1003, 1, 11, 2003, 3, 15, 1003, 3}, ordinates);
        assertEquals("{\"type\":\"MultiPolygon\",\"coordinates\":[[[[0,0],[9,0],[9,9],[0,9],[0,0]],"
                + "[[1,1],[1,2],[2.123457,2],[2.123457,1],[1,1]]],[[[20,20],[30,20],[30,30],[20,30],[20,20]]]]}", JSON.writeValueAsString(out));
        assertEquals(15, OracleGeometry.positions(out).size());
        assertNull(OracleGeometry.geoJson(2, new double[] {1, 2, 1}, new double[] {0, 0, 1, 1}), "a line has no polygon");
    }
}
