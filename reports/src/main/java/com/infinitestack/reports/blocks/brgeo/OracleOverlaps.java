package com.infinitestack.reports.blocks.brgeo;

import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.Q_EMBARGO;
import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.Q_INDIGENOUS_LAND_STUDY;
import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.Q_MUNICIPALITY;
import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.Q_RIVER_SEGMENT;
import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.Q_TASK;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

import com.infinitestack.reports.blocks.brgeo.EnvironmentalOverlapsBlock.Base;
import com.infinitestack.reports.blocks.car.CarTables;
import com.infinitestack.reports.engine.block.OracleGeometry;
import com.infinitestack.reports.engine.block.OracleMapGeometry;

/**
 * The reads of {@link EnvironmentalOverlapsBlock} on an Oracle destination: the same rows its PostGIS
 * queries give. What PostGIS does to the shapes for the map (simplify, a point inside) is done here by
 * {@link OracleMapGeometry}; they are not clipped to the map window, the drawing cuts them.
 */
final class OracleOverlaps {

    private static final String CURRENT_PROPERTY = CarTables.Q_IMOVEL_GEOMETRIA + " g ON SDO_ANYINTERACT(g.geom, input.geom) = 'TRUE'"
            + " JOIN " + CarTables.Q_IMOVEL_VERSAO
            + " v ON v.imovel_id = g.imovel_id AND v.geometria_id = g.id AND v.valido_ate IS NULL AND v.ind_status <> 'CA'";

    private final JdbcTemplate jdbc;
    /** The area, from {@link BrGeoValues#area}. */
    private final Object area;

    OracleOverlaps(JdbcTemplate jdbc, Object area) {
        this.jdbc = jdbc;
        this.area = area;
    }

    Object input() {
        return area;
    }

    private static String sql(String query) {
        return CarTables.oracle(BrGeoTables.oracle("WITH " + BrGeoValues.ORACLE_INPUT_CTE + query));
    }

    /** {area_ha, min_lon, min_lat, max_lon, max_lat, geojson, has_property}; without the box when there is no polygon. */
    Map<String, Object> area() throws SQLException {
        Map<String, Object> out = jdbc.queryForMap(sql(" SELECT area_ha, geom FROM input"), area);
        Map<String, Object> geoJson = OracleGeometry.geoJson(out.remove("geom"));
        if (geoJson == null) return out;
        double[] bounds = OracleMapGeometry.bounds(geoJson);
        out.put("min_lon", bounds[0]);
        out.put("min_lat", bounds[1]);
        out.put("max_lon", bounds[2]);
        out.put("max_lat", bounds[3]);
        out.put("geojson", geoJson);
        out.put("has_property", !jdbc.queryForList(sql(" SELECT v.id FROM input JOIN " + CURRENT_PROPERTY + " FETCH FIRST 1 ROW ONLY"), area).isEmpty());
        return out;
    }

    List<Map<String, Object>> status() {
        return jdbc.queryForList(BrGeoTables.oracle("SELECT source_id, count(*) AS partitions, count(loaded_version) AS loaded,"
                + " max(loaded_version) AS version, " + day("max(checked_at)") + " AS checked_at FROM " + Q_TASK + " GROUP BY source_id"));
    }

    List<Map<String, Object>> carLayers() {
        return jdbc.queryForList(sql(", ufs AS (SELECT DISTINCT SUBSTR(v.cod_imovel, 1, 2) AS uf FROM input JOIN " + CURRENT_PROPERTY + "),"
                + " pub AS (SELECT c.uf, c.camada, max(c.data_publicacao) AS published, max(c.concluida_em) AS finished FROM " + CarTables.Q_CARGA
                + " c JOIN ufs ON ufs.uf = c.uf WHERE c.status = 'concluida' GROUP BY c.uf, c.camada)"
                + " SELECT pub.camada AS source_id, max(n.partitions) AS partitions, count(*) AS loaded,"
                + " TO_CHAR(min(pub.published), 'YYYY-MM-DD') || ':' AS version, " + day("min(pub.finished)") + " AS checked_at"
                + " FROM pub CROSS JOIN (SELECT count(*) AS partitions FROM ufs) n GROUP BY pub.camada"), area);
    }

    Map<String, Object> carStates() {
        return jdbc.queryForMap(sql(", ufs AS (SELECT DISTINCT " + BrGeoValues.oracleText("m.sigla_uf") + " AS uf FROM input JOIN " + Q_MUNICIPALITY
                + " m ON SDO_ANYINTERACT(m.geom, input.geom) = 'TRUE' WHERE m.valid_to IS NULL),"
                + " done AS (SELECT DISTINCT c.uf FROM " + CarTables.Q_CARGA + " c WHERE c.camada = 'AREA_IMOVEL' AND c.status = 'concluida')"
                + " SELECT count(*) AS partitions, count(done.uf) AS loaded FROM ufs LEFT JOIN done ON done.uf = ufs.uf"), area);
    }

    /** The day of a timestamp in the time zone of the session, as the cast to date does on PostgreSQL. */
    private static String day(String timestamp) {
        return "TO_CHAR(" + timestamp + " AT LOCAL, 'YYYY-MM-DD')";
    }

    private static String hits(Base base) {
        return ", hits AS (SELECT /*+ NO_MERGE */ t.id, " + base.label() + " AS label, " + base.detail() + " AS detail,"
                + " SDO_GEOM.SDO_INTERSECTION(t.geom, input.geom, " + OracleGeometry.TOLERANCE + ") AS piece"
                + " FROM input CROSS JOIN " + base.from()
                + " WHERE " + base.where() + " AND SDO_ANYINTERACT(t.geom, input.geom) = 'TRUE')";
    }

    /** {@code toDraw}: the pieces go on the map, so their shapes are needed. */
    List<Map<String, Object>> pieces(Base base, double minHa, double tolerance, boolean toDraw) throws SQLException {
        List<Map<String, Object>> rows = jdbc.queryForList(sql(hits(base)
                + " SELECT m.*, count(*) OVER () AS total FROM (SELECT /*+ NO_MERGE */ hits.*, " + OracleGeometry.hectares("hits.piece") + " AS ha FROM hits) m"
                + " WHERE m.ha >= ? ORDER BY m.ha DESC, m.id FETCH FIRST " + EnvironmentalOverlapsBlock.MAX_PIECES + " ROWS ONLY"), area, minHa);
        for (Map<String, Object> row : rows) {
            Map<String, Object> geoJson = OracleGeometry.geoJson(row.remove("piece"));
            double[] point = OracleMapGeometry.pointInside(geoJson);
            row.put("lon", point[0]);
            row.put("lat", point[1]);
            if (toDraw) row.put("geojson", OracleMapGeometry.polygons(geoJson, tolerance));
        }
        // one piece covers its own area: the union, the slow part, is only for several
        if (!rows.isEmpty()) {
            rows.get(0).put("union_ha", rows.size() == 1 ? rows.get(0).get("ha") : jdbc.queryForObject(sql(hits(base)
                    + OracleGeometry.unionHectares(" FROM hits WHERE " + OracleGeometry.hectares("piece") + " >= ?")),
                    Double.class, area, minHa));
        }
        return rows;
    }

    List<Map<String, Object>> near(Base base, double tolerance, double metres) throws SQLException {
        List<Map<String, Object>> rows = jdbc.queryForList(sql(" SELECT * FROM (SELECT t.id, " + base.label() + " AS label, " + base.detail() + " AS detail,"
                + " " + OracleGeometry.distance("t.geom", "input.geom") + " AS meters, t.geom"
                + " FROM input CROSS JOIN " + base.from()
                + " WHERE " + base.where() + " AND SDO_WITHIN_DISTANCE(t.geom, input.geom, '" + OracleGeometry.within(metres) + "') = 'TRUE')"
                + " WHERE meters <= ? ORDER BY meters, label"), area, metres);
        for (Map<String, Object> row : rows) row.put("geojson", OracleMapGeometry.polygons(row.remove("geom"), tolerance));
        return rows;
    }

    List<Map<String, Object>> studies(double metres) {
        return jdbc.queryForList(sql(" SELECT * FROM (SELECT " + BrGeoValues.oracleText("t.no_ti") + " AS label, " + BrGeoValues.oracleText("t.ds_fase_ti")
                + " AS detail, " + OracleGeometry.distance("t.geom", "input.geom") + " AS meters FROM input CROSS JOIN " + Q_INDIGENOUS_LAND_STUDY + " t"
                + " WHERE t.valid_to IS NULL AND SDO_WITHIN_DISTANCE(t.geom, input.geom, '" + OracleGeometry.within(metres) + "') = 'TRUE')"
                + " WHERE meters <= ? ORDER BY meters, label"), area, metres);
    }

    List<Map<String, Object>> embargoPoints(Base embargo, Map<String, Object> box) {
        return jdbc.queryForList(sql(" SELECT " + embargo.label() + " AS label, " + embargo.detail() + " AS detail,"
                + " t.num_longitude_tad AS lon, t.num_latitude_tad AS lat FROM input CROSS JOIN " + Q_EMBARGO + " t"
                + " WHERE " + embargo.where() + " AND t.geom IS NULL AND t.num_longitude_tad BETWEEN ? AND ? AND t.num_latitude_tad BETWEEN ? AND ?"
                + " AND SDO_GEOM.RELATE(input.geom, 'ANYINTERACT', SDO_GEOMETRY(2001, " + OracleGeometry.SIRGAS_2000
                + ", SDO_POINT_TYPE(t.num_longitude_tad, t.num_latitude_tad, NULL), NULL, NULL), " + OracleGeometry.TOLERANCE + ") = 'TRUE'"
                + " ORDER BY t.dat_embargo DESC NULLS LAST, " + BrGeoValues.oracleText("t.num_tad")),
                area, box.get("min_lon"), box.get("max_lon"), box.get("min_lat"), box.get("max_lat"));
    }

    private static final class River {
        final List<double[][]> paths = new ArrayList<>();
        double km;
        int segments;
    }

    /** One row per river name, as the PostGIS query groups them. */
    List<Map<String, Object>> rivers(double[] window, double tolerance) {
        Map<String, River> byName = new LinkedHashMap<>();
        jdbc.query(sql(" SELECT s.name, s.geom, CASE WHEN SDO_GEOM.RELATE(s.geom, 'ANYINTERACT', input.geom, " + OracleGeometry.TOLERANCE + ") = 'TRUE'"
                + " THEN COALESCE(SDO_GEOM.SDO_LENGTH(SDO_GEOM.SDO_INTERSECTION(s.geom, input.geom, " + OracleGeometry.TOLERANCE + "), "
                + OracleGeometry.TOLERANCE + ", 'unit=KM'), 0) ELSE 0 END AS km"
                + " FROM input CROSS JOIN (SELECT TRIM(" + BrGeoValues.oracleText("t.noriocomp") + ") AS name, t.geom FROM " + Q_RIVER_SEGMENT + " t"
                + " WHERE SDO_FILTER(t.geom, ?) = 'TRUE' AND t.valid_to IS NULL"
                + " AND COALESCE(" + BrGeoValues.oracleText("t.dedominial") + ", '-') <> 'Linha de Costa') s"), rs -> {
            River river = byName.computeIfAbsent(rs.getString("name"), k -> new River());
            river.paths.addAll(OracleGeometry.paths(rs.getObject("geom")));
            double km = rs.getDouble("km");
            river.km += km;
            if (km > 0) river.segments++;
        }, area, OracleGeometry.box(window[0], window[1], window[2], window[3], OracleGeometry.SIRGAS_2000));

        List<Map<String, Object>> rows = new ArrayList<>();
        byName.forEach((name, river) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("km", river.km);
            row.put("segments", river.segments);
            row.put("geojson", OracleMapGeometry.lines(river.paths, tolerance));
            rows.add(row);
        });
        rows.sort(Comparator.comparingDouble((Map<String, Object> r) -> -(Double) r.get("km"))
                .thenComparing(r -> (String) r.get("name"), Comparator.nullsLast(Comparator.naturalOrder())));
        return rows;
    }
}
