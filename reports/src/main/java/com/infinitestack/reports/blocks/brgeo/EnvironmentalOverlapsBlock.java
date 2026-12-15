package com.infinitestack.reports.blocks.brgeo;

import static com.infinitestack.reports.blocks.brgeo.BrGeoTables.*;

import java.awt.Color;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.infinitestack.reports.blocks.brgeo.OverlapMapRenderer.Style;
import com.infinitestack.reports.blocks.car.CarTables;
import com.infinitestack.reports.blocks.car.PropertyMapRenderer.Viewport;
import com.infinitestack.reports.engine.DataType;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.ExecutionMetadata;
import com.infinitestack.reports.engine.block.OracleMapGeometry;
import com.infinitestack.reports.engine.block.ReportBlock;

/**
 * {@code area-environmental-overlaps}: crosses an area with the environmental and territorial bases
 * of BR Geo and with the layers declared in the CAR, measures each intersection, lists the points
 * to check and draws two maps (restrictions; water and declared areas).
 *
 * <p>The area of a base is the union of its pieces, so two polygons over the same land count once.
 * A base that BR Geo has not finished loading, or that does not monitor the area, is never reported
 * as "no overlap": {@code conclusive} is false and the template says why ({@code status}).
 */
@Component
public class EnvironmentalOverlapsBlock implements ReportBlock {

    static final double DEFAULT_MIN_OVERLAP_HA = 0.01;
    static final double DEFAULT_NEAR_KM = 10;
    static final double MAX_NEAR_KM = 50;
    static final int MAX_PIECES = 2000;
    static final int MAX_CHECKS_PER_BASE = 10;
    static final int MAP_WIDTH = 1000;
    static final int MAP_HEIGHT = 760;
    static final Duration QUERY_TIMEOUT = Duration.ofSeconds(25);
    static final Duration BLOCK_TIMEOUT = Duration.ofSeconds(60);

    /** Conclusive: the base is loaded and covers the area. */
    static final String LOADED = "loaded";
    static final String PARTIAL = "partial";
    static final String NOT_LOADED = "not_loaded";
    static final String NOT_MONITORED = "not_monitored";
    static final String NO_PROPERTY = "no_property";

    private static final Style FILL = Style.FILL;

    /**
     * A polygon base. {@code from} is the table (aliased t) and its joins, {@code where} keeps the
     * rows in effect; {@code source} is the BR Geo source, null for the CAR. {@code checks}: its
     * pieces go to the list of points to check. {@code near}: also searched around the area.
     */
    record Base(String code, String name, String publisher, String source, int color, Style style, String from, String where,
                String label, String detail, boolean checks, boolean near) {}

    private static final String CURRENT = "t.valid_to IS NULL";

    /** The usual classes in words; any other goes as INPE publishes it. */
    private static final String DETER_LABELS = BrGeoDeterAlertsBlock.CLASS_LABELS.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(e -> " WHEN '" + e.getKey() + "' THEN '" + e.getValue() + "'").collect(java.util.stream.Collectors.joining());

    /** In the order of the report; the order on the map is the reverse, so the first ones stay on top. */
    static final List<Base> BASES = bases(false);
    static final List<Base> ORACLE_BASES = bases(true);

    /** The texts of BR Geo are CLOBs on Oracle, where the labels are sorted and compared. */
    private static String text(boolean oracle, String column) {
        return oracle ? BrGeoValues.oracleText(column) : column;
    }

    /** The values that are not null, with a separator between them (concat_ws, which Oracle does not have). */
    private static String join(boolean oracle, String separator, String... values) {
        if (!oracle) return "concat_ws('" + separator + "', " + String.join(", ", values) + ")";
        return "LTRIM(" + Arrays.stream(values).map(v -> "CASE WHEN " + v + " IS NOT NULL THEN '" + separator + "' || " + v + " END")
                .collect(java.util.stream.Collectors.joining(" || ")) + ", '" + separator + "')";
    }

    private static List<Base> bases(boolean oracle) {
        UnaryOperator<String> text = column -> text(oracle, column);
        return List.of(
                new Base("TI", "Terras indígenas", "FUNAI", "funai_indigenous_lands", 0xE0A100, FILL, Q_INDIGENOUS_LAND + " t", CURRENT,
                        text.apply("t.no_ti"), text.apply("t.ds_fase_ti"), true, true),
                new Base("QUILOMBOLA", "Territórios quilombolas", "INCRA", "incra_quilombola_territories", 0xC45AD0, FILL,
                        Q_QUILOMBOLA_TERRITORY + " t", CURRENT, text.apply("t.no_comunidade"), text.apply("t.ds_fase"), true, true),
                new Base("UC", "Unidades de conservação", "MMA (CNUC)", "mma_conservation_units", 0x2E9E5B, FILL, Q_CONSERVATION_UNIT + " t",
                        CURRENT, text.apply("t.nome_uc"),
                        join(oracle, ", ", text.apply("t.categoria"), text.apply("t.grupo"), "lower(" + text.apply("t.esfera") + ")"), true, true),
                new Base("EMBARGO", "Embargos ativos", "IBAMA", "ibama_embargoes", 0xA31515, FILL, Q_EMBARGO + " t",
                        CURRENT + " AND COALESCE(" + text.apply("t.sit_cancelado") + ", 'N') <> 'S'"
                                + " AND COALESCE(" + text.apply("t.sit_desembargo") + ", 'N') <> 'S'",
                        join(oracle, " ", "'Termo'", text.apply("t.num_tad"), "NULLIF(" + text.apply("t.ser_tad") + ", '')"),
                        "CASE WHEN t.dat_embargo IS NOT NULL THEN 'embargo de ' || to_char(t.dat_embargo, 'YYYY-MM-DD') END", true, false),
                new Base("PRODES", "Desmatamento desde ago/2008 (PRODES)", "INPE", "inpe_prodes", 0x2456C4, FILL, Q_PRODES_INCREMENT + " t",
                        CURRENT + " AND " + text.apply("t.product") + " <> 'prodes_legal_amz' AND t.year >= " + BrGeoProdesBlock.FIRST_YEAR_AFTER_CUTOFF,
                        "'Desmatamento PRODES ' || t.year", "'mapeado no ano PRODES ' || t.year", true, false),
                new Base("DETER", "Alertas de desmatamento e degradação (DETER)", "INPE", "inpe_deter", 0x6D4C41, Style.OUTLINE, Q_DETER_ALERT + " t",
                        CURRENT, "CASE " + text.apply("t.classname") + DETER_LABELS + " ELSE " + text.apply("t.classname") + " END",
                        "'alerta de ' || to_char(t.view_date, 'YYYY-MM-DD')", true, false),
                car("APPS", "APP declarada", 0xE0A100, oracle),
                car("RESERVA_LEGAL", "Reserva Legal declarada", 0x2E9E5B, oracle),
                car("HIDROGRAFIA", "Hidrografia declarada", 0x2456C4, oracle));
    }

    private static Base car(String layer, String name, int color, boolean oracle) {
        return new Base(layer, name, "SICAR", null, color, FILL, CarTables.Q_FEICAO + " t JOIN " + CarTables.Q_IMOVEL_VERSAO
                + " v ON v.imovel_id = t.imovel_id AND v.valido_ate IS NULL AND v.ind_status <> 'CA'",
                "t.valido_ate IS NULL AND t.camada = '" + layer + "'", "v.cod_imovel", oracle ? "CAST(NULL AS VARCHAR2(1))" : "NULL::text", false, false);
    }

    static final String RIVER_SOURCE = "ana_hydrography";
    static final Color RIVER_COLOR = new Color(0x2456C4);

    /** Parameters: GeoJSON. */
    private static final String AREA_SQL = "WITH " + BrGeoValues.INPUT_CTE
            + " SELECT area_ha, ST_XMin(geom) AS min_lon, ST_YMin(geom) AS min_lat, ST_XMax(geom) AS max_lon, ST_YMax(geom) AS max_lat,"
            + " EXISTS (SELECT 1 FROM " + CarTables.Q_IMOVEL_GEOMETRIA + " g JOIN " + CarTables.Q_IMOVEL_VERSAO
            + " v ON v.imovel_id = g.imovel_id AND v.geometria_id = g.id AND v.valido_ate IS NULL AND v.ind_status <> 'CA'"
            + " WHERE g.geom && input.geom AND ST_Intersects(g.geom, input.geom)) AS has_property FROM input";

    /**
     * Per CAR layer, the states of the properties in the area, how many have the layer loaded, and the
     * oldest of their publications. Without it, a layer never loaded would read as "nothing declared".
     * Parameters: GeoJSON.
     */
    private static final String CAR_LAYERS_SQL = "WITH " + BrGeoValues.INPUT_CTE + ","
            + " ufs AS (SELECT DISTINCT left(v.cod_imovel, 2) AS uf FROM input JOIN " + CarTables.Q_IMOVEL_GEOMETRIA
            + " g ON g.geom && input.geom AND ST_Intersects(g.geom, input.geom) JOIN " + CarTables.Q_IMOVEL_VERSAO
            + " v ON v.imovel_id = g.imovel_id AND v.geometria_id = g.id AND v.valido_ate IS NULL AND v.ind_status <> 'CA'),"
            + " pub AS (SELECT c.uf, c.camada, max(c.data_publicacao) AS published, max(c.concluida_em) AS finished FROM " + CarTables.Q_CARGA
            + " c JOIN ufs ON ufs.uf = c.uf WHERE c.status = 'concluida' GROUP BY c.uf, c.camada)"
            + " SELECT camada AS source_id, (SELECT count(*) FROM ufs) AS partitions, count(*) AS loaded,"
            + " min(published)::date::text || ':' AS version, min(finished)::date::text AS checked_at FROM pub GROUP BY camada";

    /**
     * The states of the area and how many have the CAR properties loaded: finding no property only
     * means something when all of them do. Parameters: GeoJSON.
     */
    private static final String CAR_STATES_SQL = "WITH " + BrGeoValues.INPUT_CTE + ","
            + " ufs AS (SELECT DISTINCT m.sigla_uf AS uf FROM input JOIN " + Q_MUNICIPALITY
            + " m ON m.valid_to IS NULL AND m.geom && input.geom AND ST_Intersects(m.geom, input.geom)),"
            + " done AS (SELECT DISTINCT c.uf FROM " + CarTables.Q_CARGA + " c WHERE c.camada = 'AREA_IMOVEL' AND c.status = 'concluida')"
            + " SELECT count(*) AS partitions, count(done.uf) AS loaded FROM ufs LEFT JOIN done ON done.uf = ufs.uf";

    /** The other BR Geo sources of the reports, for the table of sources and dates: {source, name, publisher}. */
    private static final List<String[]> CONTEXT_SOURCES = List.of(
            new String[] {"ibge_municipalities", "Municípios", "IBGE"},
            new String[] {"ibge_biomes", "Biomas", "IBGE"},
            new String[] {"ibge_pedology", "Solos (1:250.000)", "IBGE"},
            new String[] {"census2017_routes", "Trajetos do Censo Agro 2017", "IBGE"},
            new String[] {"census2017_cnefe", "Endereços do Censo Agro 2017", "IBGE"},
            new String[] {"ibge_pam", "Produção Agrícola Municipal", "IBGE"},
            new String[] {"conab_progress", "Andamento de safra", "CONAB"},
            new String[] {"zarc_siszarc_risk", "Zoneamento agrícola (ZARC)", "MAPA"});

    private static final String OUTLINE_SQL = "WITH " + BrGeoValues.INPUT_CTE
            + " SELECT ST_AsGeoJSON(ST_SimplifyPreserveTopology(geom, ?), 6) FROM input";

    private static final String STATUS_SQL = "SELECT source_id, count(*) AS partitions, count(loaded_version) AS loaded,"
            + " max(loaded_version) AS version, max(checked_at)::date::text AS checked_at FROM " + Q_TASK + " GROUP BY source_id";

    /** Parameters: GeoJSON, minimum ha, simplification. The total area is the union of every piece, listed or not. */
    static String overlapSql(Base base) {
        return "WITH " + BrGeoValues.INPUT_CTE + ","
                + " hits AS MATERIALIZED (SELECT t.id, " + base.label() + " AS label, " + base.detail() + " AS detail,"
                + " ST_CollectionExtract(ST_Intersection(ST_MakeValid(t.geom), input.geom), 3) AS piece"
                + " FROM input CROSS JOIN " + base.from()
                + " WHERE " + base.where() + " AND t.geom && input.geom AND ST_Intersects(t.geom, input.geom)),"
                + " kept AS MATERIALIZED (SELECT * FROM (SELECT hits.*, ST_Area(piece::geography) / 1e4 AS ha FROM hits) m WHERE ha >= ?)"
                + " SELECT k.id, k.label, k.detail, k.ha, ST_X(p.point) AS lon, ST_Y(p.point) AS lat,"
                + " ST_AsGeoJSON(ST_SimplifyPreserveTopology(k.piece, ?), 6) AS geojson, count(*) OVER () AS total,"
                + " (SELECT ST_Area(ST_Union(piece)::geography) / 1e4 FROM kept) AS union_ha"
                + " FROM kept k CROSS JOIN LATERAL (SELECT ST_PointOnSurface(k.piece) AS point) p"
                + " ORDER BY k.ha DESC, k.id LIMIT " + MAX_PIECES;
    }

    /**
     * Polygons up to a distance from the area (0 = touches it), clipped to the map window.
     * Parameters: GeoJSON, window (4), simplification, degrees around the area, meters.
     */
    static String nearSql(Base base) {
        return "WITH " + BrGeoValues.INPUT_CTE
                + " SELECT n.* FROM (SELECT t.id, " + base.label() + " AS label, " + base.detail() + " AS detail,"
                + " ST_Distance(t.geom::geography, input.geom::geography) AS meters,"
                + " ST_AsGeoJSON(ST_SimplifyPreserveTopology(ST_ClipByBox2D(t.geom, ST_MakeEnvelope(?, ?, ?, ?, 4674)), ?), 6) AS geojson"
                + " FROM input CROSS JOIN " + base.from()
                + " WHERE " + base.where() + " AND t.geom && ST_Expand(input.geom, ?)) n WHERE n.meters <= ? ORDER BY n.meters, n.label";
    }

    /** Lands under study, which only have a point. Parameters: GeoJSON, degrees, meters. */
    private static final String STUDY_SQL = "WITH " + BrGeoValues.INPUT_CTE
            + " SELECT n.* FROM (SELECT t.no_ti AS label, t.ds_fase_ti AS detail, t.no_municipio, ST_X(t.geom) AS lon, ST_Y(t.geom) AS lat,"
            + " ST_Distance(t.geom::geography, input.geom::geography) AS meters FROM input CROSS JOIN " + Q_INDIGENOUS_LAND_STUDY + " t"
            + " WHERE t.valid_to IS NULL AND t.geom && ST_Expand(input.geom, ?)) n WHERE n.meters <= ? ORDER BY n.meters, n.label";

    /** Active embargo terms that only have a coordinate, inside the area. Parameters: GeoJSON. */
    private static String embargoPointsSql(Base embargo) {
        return "WITH " + BrGeoValues.INPUT_CTE
                + " SELECT " + embargo.label() + " AS label, " + embargo.detail() + " AS detail,"
                + " t.num_longitude_tad AS lon, t.num_latitude_tad AS lat FROM input CROSS JOIN " + Q_EMBARGO + " t"
                + " WHERE " + embargo.where() + " AND t.geom IS NULL"
                + " AND t.num_longitude_tad BETWEEN ST_XMin(input.geom) AND ST_XMax(input.geom)"
                + " AND t.num_latitude_tad BETWEEN ST_YMin(input.geom) AND ST_YMax(input.geom)"
                + " AND ST_Intersects(input.geom, ST_SetSRID(ST_MakePoint(t.num_longitude_tad, t.num_latitude_tad), 4674))"
                + " ORDER BY t.dat_embargo DESC NULLS LAST, t.num_tad";
    }

    /** Rivers in the map window, by name, with the length inside the area. Parameters: GeoJSON, window (4), simplification. */
    private static final String RIVERS_SQL = "WITH " + BrGeoValues.INPUT_CTE
            + ", w AS (SELECT ST_MakeEnvelope(?, ?, ?, ?, 4674) AS box),"
            + " s AS (SELECT NULLIF(trim(t.noriocomp), '') AS name, ST_ClipByBox2D(t.geom, w.box) AS geom,"
            + " CASE WHEN ST_Intersects(t.geom, input.geom)"
            + " THEN ST_Length(ST_CollectionExtract(ST_Intersection(t.geom, input.geom), 2)::geography) / 1000 ELSE 0 END AS km"
            + " FROM input CROSS JOIN w JOIN " + Q_RIVER_SEGMENT + " t ON t.geom && w.box"
            + " WHERE t.valid_to IS NULL AND COALESCE(t.dedominial, '') <> 'Linha de Costa')"
            + " SELECT name, sum(km) AS km, count(*) FILTER (WHERE km > 0) AS segments,"
            + " ST_AsGeoJSON(ST_Simplify(ST_Collect(geom), ?), 6) AS geojson FROM s GROUP BY name ORDER BY km DESC, name";

    private final BlockQueries queries;
    private final OverlapMapRenderer renderer = new OverlapMapRenderer();

    public EnvironmentalOverlapsBlock(BlockQueries queries) {
        this.queries = queries;
    }

    @Override
    public boolean supportsOracle() {
        return true;
    }

    @Override
    public BlockDefinition definition() {
        return new BlockDefinition("area-environmental-overlaps", "Environmental and territorial overlaps",
                "Crosses an area with indigenous lands, quilombola territories, conservation units, embargoes, deforestation, rivers and the "
                        + "layers declared in the CAR; measures each overlap, lists the points to check and draws the maps",
                "1.0.0",
                List.of(BrGeoValues.GEOMETRY_INPUT,
                        BlockPort.optional("minOverlapHa", DataType.NUMBER, "pieces smaller than this are ignored, in hectares; default 0.01"),
                        BlockPort.optional("nearKm", DataType.NUMBER,
                                "also list the protected areas up to this distance from the area, in km; default 10, at most 50")),
                List.of(
                        BlockPort.required("areaHa", DataType.NUMBER, "area of the input geometry, hectares"),
                        BlockPort.required("bases", DataType.ARRAY,
                                "one per base: {code, name, publisher, color, status, conclusive, notLoaded, partial, notMonitored, noProperty, "
                                        + "reference, checkedAt, count, hasOverlap, overlapHa, percent}; conclusive = false means the base cannot say there is no overlap"),
                        BlockPort.required("rivers", DataType.OBJECT,
                                "{status, conclusive, notLoaded, partial, checkedAt, hasRivers, lengthKm, items [{name, lengthKm, segments}]}; "
                                        + "name is null for the unnamed streams together"),
                        BlockPort.required("sources", DataType.ARRAY,
                                "every base of the reports, with its date: {name, publisher, notLoaded, noProperty, reference, checkedAt}; reference is the "
                                        + "edition or publication date when the source has one, checkedAt the last check by BR Geo (for the CAR, the load)"),
                        BlockPort.required("loaded", DataType.OBJECT,
                                "whether BR Geo finished loading what other Blocks read: {embargoes, prodes, deter, cropProduction, cropProgress, zarc, soil, protectedAreas}; "
                                        + "protectedAreas = indigenous lands, quilombola territories and conservation units, what nearby searches; "
                                        + "false means their empty result is not \"nothing found\""),
                        BlockPort.required("checks", DataType.ARRAY,
                                "points to check, numbered as on the map: {number, base, baseName, name, detail, overlapHa, percent, lat, lon}; "
                                        + "overlapHa is null for an embargo that only has a coordinate"),
                        BlockPort.required("checkCount", DataType.NUMBER, "pieces found in the bases that go to the check list"),
                        BlockPort.required("checksTruncated", DataType.BOOLEAN, "a base had more pieces than the 10 largest listed"),
                        BlockPort.required("nearby", DataType.ARRAY,
                                "protected areas outside the area, nearest first: {base, baseName, name, detail, distanceKm, onlyPoint}; "
                                        + "onlyPoint = indigenous land under study, without a limit"),
                        BlockPort.required("nearKm", DataType.NUMBER, "distance searched, km"),
                        BlockPort.required("restrictionsMap", DataType.STRING, "PNG data URL: protected areas, embargoes, deforestation and the numbered points"),
                        BlockPort.required("waterMap", DataType.STRING, "PNG data URL: rivers and the APP, legal reserve and water declared in the CAR"),
                        BlockPort.required("restrictionsLegend", DataType.ARRAY, "{name, color, fill, outline, line} of what is on restrictionsMap"),
                        BlockPort.required("waterLegend", DataType.ARRAY, "{name, color, fill, outline, line} of what is on waterMap")),
                List.of(
                        requirement(INDIGENOUS_LAND, "id", "no_ti", "ds_fase_ti", "geom", "valid_to"),
                        requirement(INDIGENOUS_LAND_STUDY, "no_ti", "ds_fase_ti", "no_municipio", "geom", "valid_to"),
                        requirement(QUILOMBOLA_TERRITORY, "id", "no_comunidade", "ds_fase", "geom", "valid_to"),
                        requirement(CONSERVATION_UNIT, "id", "nome_uc", "categoria", "grupo", "esfera", "geom", "valid_to"),
                        requirement(RIVER_SEGMENT, "noriocomp", "dedominial", "geom", "valid_to"),
                        requirement(EMBARGO, "id", "num_tad", "ser_tad", "sit_cancelado", "sit_desembargo", "dat_embargo",
                                "num_longitude_tad", "num_latitude_tad", "geom", "valid_to"),
                        requirement(PRODES_INCREMENT, "id", "product", "year", "geom", "valid_to"),
                        requirement(DETER_ALERT, "id", "product", "classname", "view_date", "geom", "valid_to"),
                        requirement(BIOME, "edition", "cd_bioma", "nm_bioma", "geom", "valid_to"),
                        requirement(MUNICIPALITY, "sigla_uf", "geom", "valid_to"),
                        requirement(TASK, "source_id", "loaded_version", "checked_at"),
                        CarTables.requirement(CarTables.FEICAO, "id", "imovel_id", "camada", "geom", "valido_ate"),
                        CarTables.requirement(CarTables.IMOVEL_VERSAO, "imovel_id", "cod_imovel", "geometria_id", "ind_status", "valido_ate"),
                        CarTables.requirement(CarTables.CARGA, "uf", "camada", "data_publicacao", "status", "concluida_em"),
                        CarTables.requirement(CarTables.IMOVEL_GEOMETRIA, "id", "imovel_id", "geom")),
                BLOCK_TIMEOUT);
    }

    @Override
    public BlockDocs docs() {
        return new BlockDocs("BR Geo",
                "Answers \"what crosses this farm?\": protected areas, embargoes, deforestation, rivers and what the CAR declares, with the "
                        + "hectares of each, the points to check in the field and two maps.",
                List.of(
                        "Cuts every base by the area and measures the pieces in geodesic hectares; overlapping pieces of a base count once.",
                        "Checks in the BR Geo control table whether each base is completely loaded, and whether DETER and PRODES monitor the biome.",
                        "Numbers the largest pieces of each restriction, with a coordinate inside the piece.",
                        "Lists the protected areas up to nearKm from the area.",
                        "Draws the two maps with Java2D, without tiles or network."),
                List.of(
                        "geometry: connect report-area.geometry.",
                        "bases goes to a table; use conclusive before writing that there is no overlap.",
                        "checks goes to a table next to restrictionsMap: the numbers are the same."),
                List.of(
                        "An overlap is a point to check, not a conclusion: the bases have different scales and dates.",
                        "Rivers are lines, so they have length and not area; springs and lakes are not in the base.",
                        "The CAR layers are the ones of every current property that cuts the area, not only of one.",
                        "Buffer zones of conservation units and state embargoes are not in the bases."),
                "FUNAI, INCRA, MMA, IBAMA, INPE and ANA in gold.br_geo_agent_app_*, and SICAR in gold.car_agent_app_*",
                "{{#<node>.bases}}{{name}}: {{overlapHa}} ha{{/<node>.bases}}");
    }

    @Override
    public Map<String, Object> execute(Map<String, Object> inputs, ExecutionMetadata metadata) {
        String geoJson = BrGeoValues.geoJson(inputs);
        double minHa = inputs.get("minOverlapHa") instanceof Number n ? Math.max(0, n.doubleValue()) : DEFAULT_MIN_OVERLAP_HA;
        double nearKm = inputs.get("nearKm") instanceof Number n ? Math.max(0, Math.min(MAX_NEAR_KM, n.doubleValue())) : DEFAULT_NEAR_KM;
        return queries.read(QUERY_TIMEOUT, jdbc -> {
            try {
                return cross(jdbc, geoJson, queries.isOracle() ? new OracleOverlaps(jdbc, BrGeoValues.area(queries, inputs)) : null, minHa, nearKm);
            } catch (SQLException e) {
                throw new IllegalStateException(e); // a geometry that came from Oracle could not be read
            }
        });
    }

    /** {@code oracle}: the reads on an Oracle destination; null on PostgreSQL. */
    private Map<String, Object> cross(JdbcTemplate jdbc, String geoJson, OracleOverlaps oracle, double minHa, double nearKm) throws SQLException {
        Map<String, Object> area = oracle != null ? oracle.area() : jdbc.queryForMap(AREA_SQL, geoJson);
        if (area.get("min_lon") == null) throw new IllegalArgumentException("the geometry has no polygon");
        double areaHa = number(area, "area_ha");
        Viewport view = Viewport.fit(number(area, "min_lon"), number(area, "min_lat"), number(area, "max_lon"), number(area, "max_lat"),
                MAP_WIDTH, MAP_HEIGHT);
        double pixel = view.degreesPerPixel();
        double[] window = window(view);
        // Degrees that surely contain nearKm, in longitude too (a degree shrinks with the latitude)
        double degrees = nearKm / 110 / view.cosLat() + 0.001;
        Map<String, Map<String, Object>> loads = new LinkedHashMap<>();
        (oracle != null ? oracle.status() : jdbc.queryForList(STATUS_SQL)).forEach(row -> loads.put((String) row.get("source_id"), row));
        (oracle != null ? oracle.carLayers() : jdbc.queryForList(CAR_LAYERS_SQL, geoJson)).forEach(row -> loads.put((String) row.get("source_id"), row));

        List<Map<String, Object>> bases = new ArrayList<>();
        List<Map<String, Object>> checks = new ArrayList<>();
        List<Map<String, Object>> nearby = new ArrayList<>();
        List<OverlapMapRenderer.Mark> marks = new ArrayList<>();
        Map<Base, List<String>> drawn = new LinkedHashMap<>();
        int checkCount = 0;
        boolean truncated = false;
        for (Base base : oracle != null ? ORACLE_BASES : BASES) {
            List<Map<String, Object>> pieces = oracle != null ? oracle.pieces(base, minHa, pixel, !base.near())
                    : jdbc.queryForList(overlapSql(base), geoJson, minHa, pixel);
            List<Map<String, Object>> points = !base.code().equals("EMBARGO") ? List.of()
                    : oracle != null ? oracle.embargoPoints(base, area) : jdbc.queryForList(embargoPointsSql(base), geoJson);
            int count = (pieces.isEmpty() ? 0 : ((Number) pieces.get(0).get("total")).intValue()) + points.size();
            double ha = pieces.isEmpty() ? 0 : number(pieces.get(0), "union_ha");
            List<String> geometries = new ArrayList<>();
            if (base.near()) {
                Set<Object> inside = new HashSet<>();
                pieces.forEach(p -> inside.add(p.get("id")));
                List<Map<String, Object>> near = oracle != null ? oracle.near(base, pixel, nearKm * 1000)
                        : jdbc.queryForList(nearSql(base), geoJson, window[0], window[1], window[2], window[3], pixel, degrees, nearKm * 1000);
                for (Map<String, Object> row : near) {
                    geometries.add((String) row.get("geojson"));
                    if (!inside.contains(row.get("id"))) nearby.add(near(base, row, false));
                }
            } else {
                pieces.forEach(p -> geometries.add((String) p.get("geojson")));
            }
            drawn.put(base, geometries);
            bases.add(base(base, status(jdbc, base, geoJson, oracle, loads, Boolean.TRUE.equals(area.get("has_property"))), loads, count, ha, areaHa));
            if (!base.checks()) continue;
            List<Map<String, Object>> found = new ArrayList<>(pieces);
            found.addAll(points);
            checkCount += count;
            truncated |= count > MAX_CHECKS_PER_BASE;
            for (Map<String, Object> row : found.subList(0, Math.min(found.size(), MAX_CHECKS_PER_BASE))) {
                Map<String, Object> check = check(checks.size() + 1, base, row, areaHa);
                checks.add(check);
                marks.add(new OverlapMapRenderer.Mark(checks.size(), number(row, "lon"), number(row, "lat")));
            }
        }
        List<Map<String, Object>> studies = oracle != null ? oracle.studies(nearKm * 1000) : jdbc.queryForList(STUDY_SQL, geoJson, degrees, nearKm * 1000);
        for (Map<String, Object> row : studies) nearby.add(near(BASES.get(0), row, true));
        nearby.sort((a, b) -> Double.compare((Double) a.get("distanceKm"), (Double) b.get("distanceKm")));

        List<Map<String, Object>> riverRows = oracle != null ? oracle.rivers(window, pixel)
                : jdbc.queryForList(RIVERS_SQL, geoJson, window[0], window[1], window[2], window[3], pixel);
        @SuppressWarnings("unchecked")
        String outline = oracle != null ? OracleMapGeometry.polygons((Map<String, Object>) area.get("geojson"), pixel)
                : jdbc.queryForObject(OUTLINE_SQL, String.class, geoJson, pixel);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("areaHa", BrGeoValues.hectares(areaHa));
        out.put("bases", bases);
        out.put("rivers", rivers(riverRows, loads));
        out.put("sources", sources(bases, loads));
        out.put("loaded", loaded(loads));
        out.put("checks", checks);
        out.put("checkCount", checkCount);
        out.put("checksTruncated", truncated);
        out.put("nearby", nearby);
        out.put("nearKm", nearKm == Math.rint(nearKm) ? (Number) (long) nearKm : (Number) nearKm);
        List<OverlapMapRenderer.Layer> restrictions = new ArrayList<>();
        List<OverlapMapRenderer.Layer> water = new ArrayList<>();
        List<Map<String, Object>> restrictionsLegend = new ArrayList<>();
        List<Map<String, Object>> waterLegend = new ArrayList<>();
        drawn.forEach((base, geometries) -> {
            if (geometries.stream().allMatch(g -> g == null)) return;
            boolean car = base.source() == null;
            (car ? water : restrictions).add(0, new OverlapMapRenderer.Layer(new Color(base.color()), base.style(), geometries));
            (car ? waterLegend : restrictionsLegend).add(legend(base.name(), new Color(base.color()), base.style()));
        });
        if (!riverRows.isEmpty()) {
            water.add(new OverlapMapRenderer.Layer(RIVER_COLOR, Style.LINE, riverRows.stream().map(r -> (String) r.get("geojson")).toList()));
            waterLegend.add(legend("Cursos d'água (ANA)", RIVER_COLOR, Style.LINE));
        }
        out.put("restrictionsMap", dataUrl(renderer.render(view, outline, restrictions, marks)));
        out.put("waterMap", dataUrl(renderer.render(view, outline, water, List.of())));
        out.put("restrictionsLegend", restrictionsLegend);
        out.put("waterLegend", waterLegend);
        return out;
    }

    /** The map window with a margin, so that clipped edges fall outside the image. */
    private static double[] window(Viewport view) {
        double lon = (view.maxLon() - view.minLon()) * 0.05;
        double lat = (view.maxLat() - view.minLat()) * 0.05;
        return new double[] {view.minLon() - lon, view.minLat() - lat, view.maxLon() + lon, view.maxLat() + lat};
    }

    private String status(JdbcTemplate jdbc, Base base, String geoJson, OracleOverlaps oracle, Map<String, Map<String, Object>> loads, boolean hasProperty) {
        if (base.source() == null) {
            if (hasProperty) return loadStatus(loads.get(base.code()));
            String properties = loadStatus(oracle != null ? oracle.carStates() : jdbc.queryForMap(CAR_STATES_SQL, geoJson));
            return properties.equals(LOADED) ? NO_PROPERTY : properties;
        }
        String loaded = loadStatus(loads.get(base.source()));
        if (loaded.equals(NOT_LOADED)) return loaded;
        Object input = oracle != null ? oracle.input() : geoJson;
        boolean monitored = switch (base.code()) {
            case "PRODES" -> MonitoringCoverage.monitored(MonitoringCoverage.check(queries, jdbc, input, Q_PRODES_INCREMENT, BrGeoProdesBlock.PRODUCTS, false));
            case "DETER" -> MonitoringCoverage.monitored(MonitoringCoverage.check(queries, jdbc, input, Q_DETER_ALERT, BrGeoDeterAlertsBlock.PRODUCTS, false));
            default -> true;
        };
        return monitored ? loaded : NOT_MONITORED;
    }

    /** Whether every partition of a BR Geo source has been loaded at least once. */
    static String loadStatus(Map<String, Object> load) {
        long loaded = load == null ? 0 : ((Number) load.get("loaded")).longValue();
        if (loaded == 0) return NOT_LOADED;
        return loaded < ((Number) load.get("partitions")).longValue() ? PARTIAL : LOADED;
    }

    private static final Pattern REFERENCE = Pattern.compile("^(\\d{4}-\\d{2}(-\\d{2})?):");

    /** The edition or date that some BR Geo versions start with (2026-07:MMA:..., 2026-12-10:667); null for the others. */
    static String reference(Object version) {
        Matcher m = REFERENCE.matcher(version == null ? "" : version.toString());
        return m.find() ? m.group(1) : null;
    }

    private static void putStatus(Map<String, Object> item, String status) {
        item.put("status", status);
        item.put("conclusive", status.equals(LOADED));
        item.put("notLoaded", status.equals(NOT_LOADED));
        item.put("partial", status.equals(PARTIAL));
        item.put("notMonitored", status.equals(NOT_MONITORED));
        item.put("noProperty", status.equals(NO_PROPERTY));
    }

    private static Map<String, Object> base(Base base, String status, Map<String, Map<String, Object>> loads, int count, double ha, double areaHa) {
        Map<String, Object> load = loads.getOrDefault(base.source() == null ? base.code() : base.source(), Map.of());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", base.code());
        item.put("name", base.name());
        item.put("publisher", base.publisher());
        item.put("color", hex(new Color(base.color())));
        putStatus(item, status);
        item.put("reference", reference(load.get("version")));
        item.put("checkedAt", load.get("checked_at"));
        item.put("count", count);
        item.put("hasOverlap", count > 0);
        item.put("overlapHa", BrGeoValues.round(ha, 2));
        item.put("percent", BrGeoValues.percent(ha, areaHa));
        return item;
    }

    private static Map<String, Object> loaded(Map<String, Map<String, Object>> loads) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("embargoes", loadStatus(loads.get("ibama_embargoes")).equals(LOADED));
        out.put("prodes", loadStatus(loads.get("inpe_prodes")).equals(LOADED));
        out.put("deter", loadStatus(loads.get("inpe_deter")).equals(LOADED));
        out.put("cropProduction", loadStatus(loads.get("ibge_pam")).equals(LOADED));
        out.put("cropProgress", loadStatus(loads.get("conab_progress")).equals(LOADED));
        out.put("zarc", loadStatus(loads.get("zarc_siszarc_risk")).equals(LOADED));
        out.put("soil", loadStatus(loads.get("ibge_pedology")).equals(LOADED));
        out.put("protectedAreas", BASES.stream().filter(Base::near)
                .allMatch(b -> loadStatus(loads.get(b.source())).equals(LOADED)));
        return out;
    }

    private static List<Map<String, Object>> sources(List<Map<String, Object>> bases, Map<String, Map<String, Object>> loads) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> base : bases) {
            out.add(source(base.get("name"), base.get("publisher"), Boolean.TRUE.equals(base.get("notLoaded")),
                    Boolean.TRUE.equals(base.get("noProperty")), base.get("reference"), base.get("checkedAt")));
        }
        List<String[]> others = new ArrayList<>();
        others.add(new String[] {RIVER_SOURCE, "Cursos d'água (Base Hidrográfica Ottocodificada)", "ANA"});
        others.addAll(CONTEXT_SOURCES);
        for (String[] s : others) {
            Map<String, Object> load = loads.getOrDefault(s[0], Map.of());
            out.add(source(s[1], s[2], loadStatus(loads.get(s[0])).equals(NOT_LOADED), false, reference(load.get("version")), load.get("checked_at")));
        }
        return out;
    }

    private static Map<String, Object> source(Object name, Object publisher, boolean notLoaded, boolean noProperty, Object reference,
                                              Object checkedAt) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("publisher", publisher);
        item.put("notLoaded", notLoaded);
        item.put("noProperty", noProperty);
        item.put("reference", reference);
        item.put("checkedAt", notLoaded ? null : checkedAt);
        return item;
    }

    private static Map<String, Object> rivers(List<Map<String, Object>> rows, Map<String, Map<String, Object>> loads) {
        List<Map<String, Object>> items = new ArrayList<>();
        double total = 0;
        for (Map<String, Object> row : rows) {
            double km = number(row, "km");
            if (km <= 0) continue;
            total += km;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", row.get("name"));
            item.put("lengthKm", BrGeoValues.round(km, 2));
            item.put("segments", row.get("segments"));
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        putStatus(out, loadStatus(loads.get(RIVER_SOURCE)));
        out.put("checkedAt", loads.getOrDefault(RIVER_SOURCE, Map.of()).get("checked_at"));
        out.put("hasRivers", !items.isEmpty());
        out.put("lengthKm", BrGeoValues.round(total, 2));
        out.put("items", items);
        return out;
    }

    private static Map<String, Object> check(int number, Base base, Map<String, Object> row, double areaHa) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("number", number);
        item.put("base", base.code());
        item.put("baseName", base.name());
        item.put("name", row.get("label"));
        item.put("detail", row.get("detail"));
        item.put("overlapHa", row.get("ha") == null ? null : BrGeoValues.round(number(row, "ha"), 2));
        item.put("percent", row.get("ha") == null ? null : BrGeoValues.percent(number(row, "ha"), areaHa));
        item.put("lat", BrGeoValues.round(number(row, "lat"), 6));
        item.put("lon", BrGeoValues.round(number(row, "lon"), 6));
        return item;
    }

    private static Map<String, Object> near(Base base, Map<String, Object> row, boolean onlyPoint) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("base", base.code());
        item.put("baseName", base.name());
        item.put("name", row.get("label"));
        item.put("detail", row.get("detail"));
        item.put("distanceKm", BrGeoValues.round(number(row, "meters") / 1000, 2));
        item.put("onlyPoint", onlyPoint);
        return item;
    }

    private static Map<String, Object> legend(String name, Color color, Style style) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("color", hex(color));
        item.put("fill", style == Style.FILL);
        item.put("outline", style == Style.OUTLINE);
        item.put("line", style == Style.LINE);
        return item;
    }

    private static String hex(Color color) {
        return String.format("#%06x", color.getRGB() & 0xFFFFFF);
    }

    private static String dataUrl(byte[] png) {
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
    }

    private static double number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).doubleValue();
    }
}
