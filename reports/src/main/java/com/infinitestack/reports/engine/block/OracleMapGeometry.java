package com.infinitestack.reports.engine.block;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * What a map needs from an SDO_GEOMETRY column: PostGIS simplifies the shape and finds a point inside it
 * in SQL (ST_SimplifyPreserveTopology, ST_PointOnSurface); on Oracle it is done here, over the GeoJSON of
 * {@link OracleGeometry#geoJson}.
 */
public final class OracleMapGeometry {

    private static final ObjectMapper JSON = new ObjectMapper();

    private OracleMapGeometry() {}

    /** The polygons of the column as GeoJSON text, without the vertices closer than {@code tolerance} (degrees) to the line that stays; null when it has none. */
    public static String polygons(Object column, double tolerance) throws SQLException {
        Map<String, Object> geoJson = OracleGeometry.geoJson(column);
        return geoJson == null ? null : polygons(geoJson, tolerance);
    }

    /** {@link #polygons(Object, double)} of a geometry given by {@link OracleGeometry#geoJson}. */
    public static String polygons(Map<String, Object> geoJson, double tolerance) {
        List<Object> polygons = new ArrayList<>();
        for (List<List<List<BigDecimal>>> rings : rings(geoJson)) {
            List<Object> simplified = new ArrayList<>();
            for (List<List<BigDecimal>> ring : rings) {
                double[][] points = new double[ring.size()][];
                for (int i = 0; i < points.length; i++) points[i] = new double[] {ring.get(i).get(0).doubleValue(), ring.get(i).get(1).doubleValue()};
                double[][] kept = simplify(points, tolerance);
                // too small to show: the ring stays whole rather than collapsing into a line
                simplified.add(kept.length < 4 ? points : kept);
            }
            polygons.add(simplified);
        }
        return json("MultiPolygon", polygons);
    }

    /** Lines given by {@link OracleGeometry#paths}, as {@link #polygons}. */
    public static String lines(List<double[][]> paths, double tolerance) {
        List<Object> lines = new ArrayList<>();
        for (double[][] path : paths) lines.add(simplify(path, tolerance));
        return json("MultiLineString", lines);
    }

    /** {min longitude, min latitude, max longitude, max latitude} of a geometry given by {@link OracleGeometry#geoJson}. */
    public static double[] bounds(Map<String, Object> geoJson) {
        double[] out = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        for (List<BigDecimal> p : OracleGeometry.positions(geoJson)) {
            for (int axis = 0; axis < 2; axis++) {
                out[axis] = Math.min(out[axis], p.get(axis).doubleValue());
                out[axis + 2] = Math.max(out[axis + 2], p.get(axis).doubleValue());
            }
        }
        return out;
    }

    /**
     * {longitude, latitude} of a point inside the geometry, chosen as ST_PointOnSurface does: the middle of
     * the widest stretch that a horizontal line through the middle of each polygon has inside it.
     */
    public static double[] pointInside(Map<String, Object> geoJson) {
        double[] best = null;
        double widest = -1;
        for (List<List<List<BigDecimal>>> rings : rings(geoJson)) {
            double y = scanLine(rings);
            List<Double> crossings = new ArrayList<>();
            for (List<List<BigDecimal>> ring : rings) {
                for (int i = 1; i < ring.size(); i++) {
                    double x0 = ring.get(i - 1).get(0).doubleValue();
                    double y0 = ring.get(i - 1).get(1).doubleValue();
                    double x1 = ring.get(i).get(0).doubleValue();
                    double y1 = ring.get(i).get(1).doubleValue();
                    if (y0 > y != y1 > y) crossings.add(x0 + (y - y0) * (x1 - x0) / (y1 - y0));
                }
            }
            Collections.sort(crossings);
            for (int i = 1; i < crossings.size(); i += 2) {
                double width = crossings.get(i) - crossings.get(i - 1);
                if (width > widest) {
                    widest = width;
                    best = new double[] {(crossings.get(i) + crossings.get(i - 1)) / 2, y};
                }
            }
        }
        if (best != null) return best;
        // a sliver thinner than the 6 decimals of the GeoJSON
        List<BigDecimal> first = OracleGeometry.positions(geoJson).get(0);
        return new double[] {first.get(0).doubleValue(), first.get(1).doubleValue()};
    }

    /** A latitude near the middle of the polygon that passes through none of its vertices. */
    private static double scanLine(List<List<List<BigDecimal>>> rings) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (List<BigDecimal> p : rings.get(0)) {
            min = Math.min(min, p.get(1).doubleValue());
            max = Math.max(max, p.get(1).doubleValue());
        }
        double middle = (min + max) / 2;
        for (List<List<BigDecimal>> ring : rings) {
            for (List<BigDecimal> p : ring) {
                double y = p.get(1).doubleValue();
                if (y <= middle) min = Math.max(min, y); else max = Math.min(max, y);
            }
        }
        return (min + max) / 2;
    }

    /** The polygons of a Polygon or MultiPolygon: each is its rings, the outer first. */
    @SuppressWarnings("unchecked")
    private static List<List<List<List<BigDecimal>>>> rings(Map<String, Object> geoJson) {
        Object coordinates = geoJson.get("coordinates");
        return "Polygon".equals(geoJson.get("type")) ? List.of((List<List<List<BigDecimal>>>) coordinates)
                : (List<List<List<List<BigDecimal>>>>) coordinates;
    }

    /** Douglas-Peucker: both ends stay, and the vertices farther than the tolerance from the line between the ones that stay. */
    static double[][] simplify(double[][] points, double tolerance) {
        if (points.length < 3) return points;
        boolean[] keep = new boolean[points.length];
        keep[0] = true;
        keep[points.length - 1] = true;
        List<int[]> pending = new ArrayList<>(); // a list, not recursion: a river has thousands of vertices
        pending.add(new int[] {0, points.length - 1});
        while (!pending.isEmpty()) {
            int[] span = pending.remove(pending.size() - 1);
            double farthest = tolerance;
            int index = -1;
            for (int i = span[0] + 1; i < span[1]; i++) {
                double d = distance(points[i], points[span[0]], points[span[1]]);
                if (d > farthest) {
                    farthest = d;
                    index = i;
                }
            }
            if (index < 0) continue;
            keep[index] = true;
            pending.add(new int[] {span[0], index});
            pending.add(new int[] {index, span[1]});
        }
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < points.length; i++) if (keep[i]) out.add(points[i]);
        return out.toArray(double[][]::new);
    }

    private static double distance(double[] p, double[] a, double[] b) {
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double square = dx * dx + dy * dy;
        double t = square == 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / square));
        return Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy);
    }

    private static String json(String type, List<Object> coordinates) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("coordinates", coordinates);
        try {
            return JSON.writeValueAsString(out);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot write the geometry", e);
        }
    }
}
