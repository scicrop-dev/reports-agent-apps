package com.infinitestack.reports.blocks.car;

import static com.infinitestack.reports.blocks.car.CarTables.*;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.infinitestack.reports.engine.DataType;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.ExecutionMetadata;
import com.infinitestack.reports.engine.block.OracleGeometry;
import com.infinitestack.reports.engine.block.OracleMapGeometry;
import com.infinitestack.reports.engine.block.ReportBlock;

/**
 * {@code car-property-geometry}: the current geometry of a CAR property as GeoJSON (SIRGAS 2000,
 * SRID 4674), with its computed area, a point inside it, its bounding box and vertex count.
 * The point uses {@code ST_PointOnSurface}, not the centroid, so it always falls inside the polygon.
 * A property removed from the SICAR gives the geometry of its last version
 * ({@link CarTables#VERSION_IN_EFFECT}). {@link #SQL} is reused by {@code report-area}: keep its
 * name and output columns.
 */
@Component
public class CarPropertyGeometryBlock implements ReportBlock {

    private static final ObjectMapper JSON = new ObjectMapper();

    static final String SQL = "SELECT ST_AsGeoJSON(g.geom, 6) AS geojson,"
            + " COALESCE(g.area_calc_ha, (ST_Area(g.geom::geography) / 1e4)::numeric) AS area_ha,"
            + " ST_Y(ST_PointOnSurface(g.geom)) AS lat, ST_X(ST_PointOnSurface(g.geom)) AS lon,"
            + " ST_XMin(g.geom) AS min_lon, ST_YMin(g.geom) AS min_lat,"
            + " ST_XMax(g.geom) AS max_lon, ST_YMax(g.geom) AS max_lat,"
            + " ST_NPoints(g.geom) AS vertices"
            + " FROM " + Q_IMOVEL + " i"
            + VERSION_IN_EFFECT
            + " JOIN " + Q_IMOVEL_GEOMETRIA + " g ON g.id = v.geometria_id"
            + " WHERE i.cod_imovel = ?";
    static final String ORACLE_SQL = CarTables.oracle("SELECT g.geom, COALESCE(g.area_calc_ha, (ST_Area(g.geom::geography) / 1e4)::numeric) AS area_ha"
            + " FROM " + Q_IMOVEL + " i"
            + VERSION_IN_EFFECT
            + " JOIN " + Q_IMOVEL_GEOMETRIA + " g ON g.id = v.geometria_id"
            + " WHERE i.cod_imovel = ?");

    private final BlockQueries queries;

    public CarPropertyGeometryBlock(BlockQueries queries) {
        this.queries = queries;
    }

    @Override
    public boolean supportsOracle() {
        return true;
    }

    @Override
    public BlockDefinition definition() {
        return new BlockDefinition("car-property-geometry", "CAR property geometry",
                "Current geometry of a CAR property as GeoJSON, with area, inner point, bounding box and vertex count",
                "1.0.1",
                List.of(CarValues.COD_IMOVEL_INPUT),
                List.of(
                        BlockPort.required("geometry", DataType.GEOMETRY, "GeoJSON geometry, SRID 4674"),
                        BlockPort.required("areaHa", DataType.NUMBER, "computed area, hectares"),
                        BlockPort.required("centroidLat", DataType.NUMBER, "latitude of a point inside the property"),
                        BlockPort.required("centroidLon", DataType.NUMBER, "longitude of a point inside the property"),
                        BlockPort.required("bbox", DataType.OBJECT, "{minLon, minLat, maxLon, maxLat}"),
                        BlockPort.required("vertices", DataType.NUMBER, "number of vertices")),
                List.of(
                        requirement(IMOVEL, "id", "cod_imovel", "removido_em"),
                        requirement(IMOVEL_VERSAO, "imovel_id", "valido_ate", "valido_de", "geometria_id"),
                        requirement(IMOVEL_GEOMETRIA, "id", "geom", "area_calc_ha")),
                null);
    }

    @Override
    public BlockDocs docs() {
        return new BlockDocs("CAR",
                "Gives the boundary of a CAR property as a geometry, plus its computed area, a reference point "
                        + "inside it and its bounding box. It is the bridge from the CAR to every spatial Block.",
                List.of(
                        "Takes the geometry of the current registration version; for a property removed from the SICAR, "
                                + "the geometry of its last version.",
                        "Returns it as GeoJSON in SIRGAS 2000 (SRID 4674), with 6 decimals.",
                        "Computes the reference point with ST_PointOnSurface, so it always falls inside the polygon."),
                List.of(
                        "codImovel: the same report input as car-property.",
                        "geometry: connect it to brgeo-biomes, brgeo-municipalities, brgeo-embargoes, brgeo-deter-alerts, "
                                + "brgeo-prodes and sathub-index-series, which all analyse an area."),
                List.of(
                        "The computed area can differ a little from the declared one (car-property.declaredAreaHa).",
                        "The geometry is the declared drawing; it may overlap neighbours (see car-overlaps)."),
                "SICAR, gold.car_agent_app_imovel_geometria",
                "Area calculada: {{<node>.areaHa}} ha - ponto {{<node>.centroidLat}}, {{<node>.centroidLon}}");
    }

    @Override
    public Map<String, Object> execute(Map<String, Object> inputs, ExecutionMetadata metadata) {
        String codImovel = CarValues.codImovel(inputs);
        return read(queries, codImovel);
    }

    /** The outputs of this Block for a property; {@code report-area} gives the same ones for a CAR code. */
    static Map<String, Object> read(BlockQueries queries, String codImovel) {
        List<Map<String, Object>> rows = queries.read(CarValues.QUERY_TIMEOUT, jdbc -> queries.isOracle()
                ? jdbc.query(ORACLE_SQL, (rs, n) -> oracleArea(multiPolygon(OracleGeometry.geoJson(rs.getObject("geom"))), rs.getBigDecimal("area_ha")), codImovel)
                : jdbc.query(SQL, (rs, n) -> area(parseGeoJson(rs.getString("geojson")), rs.getBigDecimal("area_ha"),
                        rs.getBigDecimal("lat"), rs.getBigDecimal("lon"), rs.getBigDecimal("min_lon"), rs.getBigDecimal("min_lat"),
                        rs.getBigDecimal("max_lon"), rs.getBigDecimal("max_lat"), rs.getInt("vertices")), codImovel));
        if (rows.isEmpty()) throw CarValues.notFound(codImovel);
        return rows.get(0);
    }

    /** The outputs about an area. */
    static Map<String, Object> area(Map<String, Object> geometry, BigDecimal areaHa, BigDecimal lat, BigDecimal lon,
                                    BigDecimal minLon, BigDecimal minLat, BigDecimal maxLon, BigDecimal maxLat, int vertices) {
        Map<String, Object> bbox = new LinkedHashMap<>();
        bbox.put("minLon", coordinate(minLon));
        bbox.put("minLat", coordinate(minLat));
        bbox.put("maxLon", coordinate(maxLon));
        bbox.put("maxLat", coordinate(maxLat));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("geometry", geometry);
        out.put("areaHa", CarValues.hectares(areaHa));
        out.put("centroidLat", coordinate(lat));
        out.put("centroidLon", coordinate(lon));
        out.put("bbox", bbox);
        out.put("vertices", vertices);
        return out;
    }

    /** {@link #area} of a geometry read from Oracle: the point, the box and the vertices are found on its GeoJSON. */
    static Map<String, Object> oracleArea(Map<String, Object> geoJson, BigDecimal areaHa) {
        double[] point = OracleMapGeometry.pointInside(geoJson);
        double[] bounds = OracleMapGeometry.bounds(geoJson);
        int vertices = OracleGeometry.positions(geoJson).size();
        // ST_AsGeoJSON writes it for SIRGAS 2000; kept so that the output is the same on both databases.
        geoJson.put("crs", Map.of("type", "name", "properties", Map.of("name", "EPSG:4674")));
        return area(geoJson, areaHa, BigDecimal.valueOf(point[1]), BigDecimal.valueOf(point[0]), BigDecimal.valueOf(bounds[0]),
                BigDecimal.valueOf(bounds[1]), BigDecimal.valueOf(bounds[2]), BigDecimal.valueOf(bounds[3]), vertices);
    }

    /** The PostGIS column is a MultiPolygon even with one polygon. */
    private static Map<String, Object> multiPolygon(Map<String, Object> geoJson) {
        if ("Polygon".equals(geoJson.get("type"))) {
            geoJson.put("type", "MultiPolygon");
            geoJson.put("coordinates", List.of(geoJson.get("coordinates")));
        }
        return geoJson;
    }

    /** Coordinates with 6 decimals, the precision of the GeoJSON. */
    private static Double coordinate(BigDecimal value) {
        return CarValues.round(value, 6);
    }

    static Map<String, Object> parseGeoJson(String geojson) {
        try {
            return JSON.readValue(geojson, new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("invalid GeoJSON from the database", e);
        }
    }
}
