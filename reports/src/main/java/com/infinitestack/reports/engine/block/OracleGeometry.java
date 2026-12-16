package com.infinitestack.reports.engine.block;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Struct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.SqlTypeValue;

import oracle.jdbc.OracleConnection;

/**
 * GeoJSON to Oracle's SDO_GEOMETRY and back, as JDBC objects. The database could convert GeoJSON
 * itself (SDO_UTIL.FROM_GEOJSON), but that runs in its embedded JVM, which some installations do not
 * have; Satellite Hub writes and reads its areas the same way.
 *
 * <p>Only polygons: the other parts of a geometry are dropped, as ST_CollectionExtract(geom, 3) does
 * in the PostGIS queries. Coordinates are taken as WGS 84 (SIRGAS 2000 is less than a metre away).
 */
public final class OracleGeometry {

    /** Tolerance of the geodetic operations, in metres: the smallest Oracle accepts. */
    public static final String TOLERANCE = "0.05";

    /**
     * The polygons of a parameter made valid and merged into one geometry; bind it with {@link #param}.
     * They go one by one: RECTIFY_GEOMETRY on a multipolygon drops the part that two of its polygons share
     * when their edges nearly coincide (34% of the pairs of overlapping rectangles tried).
     */
    public static final String VALID_PARAM = "(SELECT SDO_AGGR_UNION(SDOAGGRTYPE(SDO_UTIL.RECTIFY_GEOMETRY(VALUE(p), " + TOLERANCE + "), " + TOLERANCE + "))"
            + " FROM TABLE(CAST(? AS MDSYS.SDO_GEOMETRY_ARRAY)) p)";

    /** WGS 84, the one of Satellite Hub. */
    public static final int WGS84 = 4326;
    /** SIRGAS 2000, the one of BR Geo. */
    public static final int SIRGAS_2000 = 4674;

    private OracleGeometry() {}

    /** Geodesic area of an SDO_GEOMETRY expression, in hectares; 0 when it is empty. */
    public static String hectares(String geometry) {
        return "COALESCE(SDO_GEOM.SDO_AREA(" + geometry + ", " + TOLERANCE + ", 'unit=SQ_M') / 10000, 0)";
    }

    /**
     * The select of the area of the union of some geometries, in hectares. {@code rows}: the FROM, and
     * WHERE, that gives them in the column {@code piece}. They are merged by tens, and those again: all
     * at once, 2,000 overlapping pieces take 22 s instead of 4.
     */
    public static String unionHectares(String rows) {
        String union = "SDO_AGGR_UNION(SDOAGGRTYPE(piece, " + TOLERANCE + "))";
        String byTens = "SELECT FLOOR(n / 10) AS n, " + union + " AS piece FROM (%s) GROUP BY FLOOR(n / 10)";
        return " SELECT " + hectares(union) + " FROM (" + String.format(byTens, String.format(byTens, "SELECT ROWNUM AS n, piece" + rows)) + ")";
    }

    /** Hectares of {@code area} covered by {@code polygon}. Does not cut when the polygon has all of it, the usual case of a municipality or a biome. */
    public static String overlapHectares(String polygon, String area) {
        return "CASE WHEN SDO_GEOM.RELATE(" + polygon + ", 'CONTAINS+COVERS+EQUAL', " + area + ", " + TOLERANCE + ") <> 'FALSE' THEN "
                + hectares(area) + " ELSE " + hectares("SDO_GEOM.SDO_INTERSECTION(" + polygon + ", " + area + ", " + TOLERANCE + ")") + " END";
    }

    /** Distance between two geometries, in metres. */
    public static String distance(String a, String b) {
        return "SDO_GEOM.SDO_DISTANCE(" + a + ", " + b + ", " + TOLERANCE + ", 'unit=M')";
    }

    /** The parameter of SDO_WITHIN_DISTANCE for a distance in metres. */
    public static String within(double metres) {
        return "distance=" + BigDecimal.valueOf(Math.max(metres, 0.05)).toPlainString() + " unit=M";
    }

    /** {@link #param(Object, int)} in WGS 84. */
    public static SqlTypeValue param(Object geoJson) {
        return param(geoJson, WGS84);
    }

    /**
     * The polygons of a GeoJSON geometry (the object, not its text) as the parameter of {@link #VALID_PARAM}.
     * {@code srid} must be the one of the column it is compared with.
     */
    public static SqlTypeValue param(Object geoJson, int srid) {
        List<Shape> shapes = polygons(geoJson).stream().map(OracleGeometry::shape).toList();
        return (statement, index, sqlType, typeName) -> {
            Connection connection = statement.getConnection();
            Struct[] geometries = new Struct[shapes.size()];
            for (int i = 0; i < geometries.length; i++) geometries[i] = struct(connection, shapes.get(i), srid);
            statement.setObject(index, connection.unwrap(OracleConnection.class).createOracleArray("MDSYS.SDO_GEOMETRY_ARRAY", geometries));
        };
    }

    /** A rectangle in degrees as a query parameter that is the SDO_GEOMETRY itself. */
    public static SqlTypeValue box(double west, double south, double east, double north, int srid) {
        Shape shape = new Shape(new int[] {1, 1003, 1}, new double[] {west, south, east, south, east, north, west, north, west, south});
        return (statement, index, sqlType, typeName) -> statement.setObject(index, struct(statement.getConnection(), shape, srid));
    }

    private static Struct struct(Connection connection, Shape shape, int srid) throws SQLException {
        OracleConnection oracle = connection.unwrap(OracleConnection.class);
        return oracle.createStruct("MDSYS.SDO_GEOMETRY", new Object[] {
                2003, srid, null,
                oracle.createOracleArray("MDSYS.SDO_ELEM_INFO_ARRAY", shape.elements()),
                oracle.createOracleArray("MDSYS.SDO_ORDINATE_ARRAY", shape.ordinates())});
    }

    /** The two arrays of the SDO_GEOMETRY of a polygon: where each ring starts and what it is, and the coordinates. */
    record Shape(int[] elements, double[] ordinates) {}

    /** The rings of each polygon with an outer ring, as {longitude, latitude} and in the direction Oracle wants. */
    static List<List<List<double[]>>> polygons(Object geoJson) {
        List<List<?>> found = new ArrayList<>();
        collectPolygons(geoJson, found);
        List<List<List<double[]>>> out = new ArrayList<>();
        for (List<?> polygon : found) {
            List<List<double[]>> rings = new ArrayList<>();
            for (int r = 0; r < polygon.size(); r++) {
                boolean outer = r == 0;
                List<double[]> ring = ring(polygon.get(r));
                if (ring.size() < 4) {
                    if (outer) break; // no outer ring, no polygon
                    continue;
                }
                // the outer ring counterclockwise and the holes clockwise
                if (outer != signedArea(ring) > 0) Collections.reverse(ring);
                rings.add(ring);
            }
            if (!rings.isEmpty()) out.add(rings);
        }
        if (out.isEmpty()) throw new IllegalArgumentException("the geometry has no polygon");
        return out;
    }

    static Shape shape(List<List<double[]>> rings) {
        List<Integer> elements = new ArrayList<>();
        List<Double> ordinates = new ArrayList<>();
        for (int r = 0; r < rings.size(); r++) {
            elements.addAll(List.of(ordinates.size() + 1, r == 0 ? 1003 : 2003, 1));
            for (double[] point : rings.get(r)) {
                ordinates.add(point[0]);
                ordinates.add(point[1]);
            }
        }
        return new Shape(elements.stream().mapToInt(Integer::intValue).toArray(), ordinates.stream().mapToDouble(Double::doubleValue).toArray());
    }

    private static void collectPolygons(Object value, List<List<?>> out) {
        if (!(value instanceof Map<?, ?> geometry)) return;
        Object type = geometry.get("type");
        if ("Feature".equals(type)) collectPolygons(geometry.get("geometry"), out);
        else if ("FeatureCollection".equals(type)) list(geometry.get("features")).forEach(f -> collectPolygons(f, out));
        else if ("GeometryCollection".equals(type)) list(geometry.get("geometries")).forEach(g -> collectPolygons(g, out));
        else if ("Polygon".equals(type)) out.add(list(geometry.get("coordinates")));
        else if ("MultiPolygon".equals(type)) list(geometry.get("coordinates")).forEach(p -> out.add(list(p)));
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    private static List<double[]> ring(Object value) {
        List<double[]> out = new ArrayList<>();
        for (Object position : list(value)) {
            List<?> p = list(position);
            if (p.size() < 2 || !(p.get(0) instanceof Number x) || !(p.get(1) instanceof Number y)) {
                throw new IllegalArgumentException("geometry has a position that is not [longitude, latitude]");
            }
            double lon = x.doubleValue();
            double lat = y.doubleValue();
            if (!(Math.abs(lon) <= 180) || !(Math.abs(lat) <= 90)) {
                throw new IllegalArgumentException("the polygon coordinates must be longitude/latitude in degrees");
            }
            out.add(new double[] {lon, lat});
        }
        if (!out.isEmpty()) {
            double[] first = out.get(0);
            double[] last = out.get(out.size() - 1);
            if (first[0] != last[0] || first[1] != last[1]) out.add(first);
        }
        return out;
    }

    private static double signedArea(List<double[]> ring) {
        double sum = 0;
        for (int i = 1; i < ring.size(); i++) {
            double[] a = ring.get(i - 1);
            double[] b = ring.get(i);
            sum += a[0] * b[1] - b[0] * a[1];
        }
        return sum / 2;
    }

    /** The polygons of an SDO_GEOMETRY column as GeoJSON with 6 decimals (ST_AsGeoJSON(geom, 6)); null when it has none. */
    public static Map<String, Object> geoJson(Object column) throws SQLException {
        if (!(column instanceof Struct struct)) return null;
        Object[] attributes = struct.getAttributes();
        if (attributes[3] == null || attributes[4] == null) return null;
        int dimensions = attributes[0] == null ? 2 : Math.max(2, ((Number) attributes[0]).intValue() / 1000);
        return geoJson(dimensions, numbers(attributes[3]), numbers(attributes[4]));
    }

    static Map<String, Object> geoJson(int dimensions, double[] elements, double[] ordinates) {
        List<List<List<List<BigDecimal>>>> polygons = new ArrayList<>();
        for (int i = 0; i + 2 < elements.length; i += 3) {
            int type = (int) elements[i + 1];
            if (type != 1003 && type != 2003) continue; // a point or a line of a collection
            if (elements[i + 2] != 1 && elements[i + 2] != 3) throw new IllegalStateException("SDO_GEOMETRY with arcs is not supported");
            int from = (int) elements[i] - 1;
            int to = i + 3 < elements.length ? (int) elements[i + 3] - 1 : ordinates.length;
            List<List<BigDecimal>> ring = new ArrayList<>();
            for (int k = from; k + 1 < to; k += dimensions) ring.add(position(ordinates[k], ordinates[k + 1]));
            if (elements[i + 2] == 3 && ring.size() == 2) ring = rectangle(ring, type == 1003);
            if (type == 1003) polygons.add(new ArrayList<>());
            if (!polygons.isEmpty()) polygons.get(polygons.size() - 1).add(ring);
        }
        if (polygons.isEmpty()) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", polygons.size() == 1 ? "Polygon" : "MultiPolygon");
        out.put("coordinates", polygons.size() == 1 ? polygons.get(0) : polygons);
        return out;
    }

    /** The lines of an SDO_GEOMETRY column, and the rings of its polygons, as sequences of {longitude, latitude}. */
    public static List<double[][]> paths(Object column) throws SQLException {
        List<double[][]> out = new ArrayList<>();
        if (!(column instanceof Struct struct)) return out;
        Object[] attributes = struct.getAttributes();
        if (attributes[3] == null || attributes[4] == null) return out;
        int dimensions = Math.max(2, ((Number) attributes[0]).intValue() / 1000);
        double[] elements = numbers(attributes[3]);
        double[] ordinates = numbers(attributes[4]);
        for (int i = 0; i + 2 < elements.length; i += 3) {
            int type = (int) elements[i + 1];
            if (type != 2 && type != 1003 && type != 2003) continue;
            if (elements[i + 2] != 1) throw new IllegalStateException("SDO_GEOMETRY with arcs is not supported");
            int from = (int) elements[i] - 1;
            int to = i + 3 < elements.length ? (int) elements[i + 3] - 1 : ordinates.length;
            double[][] path = new double[(to - from) / dimensions][];
            for (int k = 0; k < path.length; k++) path[k] = new double[] {ordinates[from + k * dimensions], ordinates[from + k * dimensions + 1]};
            out.add(path);
        }
        return out;
    }

    /** Every [longitude, latitude] of a geometry given by {@link #geoJson}. */
    @SuppressWarnings("unchecked")
    public static List<List<BigDecimal>> positions(Map<String, Object> geoJson) {
        List<?> coordinates = (List<?>) geoJson.get("coordinates");
        List<List<BigDecimal>> out = new ArrayList<>();
        for (Object polygon : "Polygon".equals(geoJson.get("type")) ? List.of(coordinates) : coordinates) {
            for (Object ring : (List<?>) polygon) out.addAll((List<List<BigDecimal>>) ring);
        }
        return out;
    }

    /** [longitude, latitude] of a point SDO_GEOMETRY column, stored in SDO_POINT or as its only ordinate pair; null without one. */
    public static double[] point(Object column) throws SQLException {
        if (!(column instanceof Struct struct)) return null;
        Object[] attributes = struct.getAttributes();
        if (attributes[2] instanceof Struct point) {
            Object[] xyz = point.getAttributes();
            return new double[] {((Number) xyz[0]).doubleValue(), ((Number) xyz[1]).doubleValue()};
        }
        if (attributes[4] == null) return null;
        double[] ordinates = numbers(attributes[4]);
        return ordinates.length < 2 ? null : new double[] {ordinates[0], ordinates[1]};
    }

    /** Oracle stores an optimized rectangle by two opposite corners. */
    private static List<List<BigDecimal>> rectangle(List<List<BigDecimal>> corners, boolean outer) {
        List<BigDecimal> a = corners.get(0);
        List<BigDecimal> c = corners.get(1);
        List<BigDecimal> b = List.of(c.get(0), a.get(1));
        List<BigDecimal> d = List.of(a.get(0), c.get(1));
        return outer ? List.of(a, b, c, d, a) : List.of(a, d, c, b, a);
    }

    private static List<BigDecimal> position(double lon, double lat) {
        return List.of(decimal(lon), decimal(lat));
    }

    private static BigDecimal decimal(double value) {
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
        return rounded.scale() < 0 ? rounded.setScale(0) : rounded;
    }

    private static double[] numbers(Object array) throws SQLException {
        Object[] values = (Object[]) ((Array) array).getArray();
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) out[i] = values[i] == null ? 0 : ((Number) values[i]).doubleValue();
        return out;
    }
}
