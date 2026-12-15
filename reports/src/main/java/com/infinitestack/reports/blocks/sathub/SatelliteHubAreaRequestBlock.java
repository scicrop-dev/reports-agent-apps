package com.infinitestack.reports.blocks.sathub;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.infinitestack.reports.engine.DataType;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.DataRequirement;
import com.infinitestack.reports.engine.block.ExecutionMetadata;
import com.infinitestack.reports.engine.block.OracleGeometry;
import com.infinitestack.reports.engine.block.ReportBlock;

/**
 * {@code sathub-area-request}: makes sure Satellite Hub has the area of the report. When the area is
 * not registered there, asks Satellite Hub to register and process it; while that runs, the outputs
 * are {@link #pending} and the execution waits.
 *
 * <p>Satellite Hub being away does not fail it: {@code geometry} goes on to the Blocks that read the series,
 * which still show what Satellite Hub already has.
 */
@Component
public class SatelliteHubAreaRequestBlock implements ReportBlock {

    static final int DEFAULT_DAYS = 365;
    static final int MAX_DAYS = 1830;
    /** Farms registered by the customer cover the area when they hold at least this share of it. */
    static final double REGISTERED_SHARE = 0.5;

    private static final Logger log = LoggerFactory.getLogger(SatelliteHubAreaRequestBlock.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Share of the area inside farms that came from the customer's own source (agent_uuid) and already
     * have values. The areas of requests have no agent_uuid: their state comes from Satellite Hub.
     */
    static final String REGISTERED_SQL = "WITH input AS (SELECT ST_CollectionExtract(ST_MakeValid("
            + "ST_SetSRID(ST_GeomFromGeoJSON(?), 4326)), 3) AS geom)"
            + " SELECT COALESCE(ST_Area(ST_Union(ST_CollectionExtract(ST_Intersection(ST_MakeValid(a.geom), input.geom), 3))::geography)"
            + " / NULLIF(max(ST_Area(input.geom::geography)), 0), 0)"
            + " FROM input JOIN gold.satellite_hub_areas a ON a.geom && input.geom AND ST_Intersects(a.geom, input.geom)"
            + " WHERE a.agent_uuid IS NOT NULL"
            + " AND EXISTS (SELECT 1 FROM gold.satellite_hub_analytics_values v WHERE v.area_id = a.id)";

    /** {@link #REGISTERED_SQL} on Oracle. No row when no such farm touches the area. */
    static final String ORACLE_REGISTERED_SQL = "SELECT " + OracleGeometry.hectares("SDO_GEOM.SDO_INTERSECTION(farms, area, " + OracleGeometry.TOLERANCE + ")")
            + " / NULLIF(" + OracleGeometry.hectares("area") + ", 0) FROM ("
            + "SELECT SDO_AGGR_UNION(SDOAGGRTYPE(a.geom, " + OracleGeometry.TOLERANCE + ")) AS farms"
            + " FROM GOLD_SATELLITE_HUB_AREAS a WHERE SDO_ANYINTERACT(a.geom, " + OracleGeometry.VALID_PARAM + ") = 'TRUE'"
            + " AND a.agent_uuid IS NOT NULL"
            + " AND EXISTS (SELECT 1 FROM GOLD_SATELLITE_HUB_ANALYTICS_VALUES v WHERE v.area_id = a.id))"
            + " CROSS JOIN (SELECT " + OracleGeometry.VALID_PARAM + " AS area FROM dual) WHERE farms IS NOT NULL";

    private final BlockQueries queries;
    private final AreaRequests requests;

    public SatelliteHubAreaRequestBlock(BlockQueries queries, AreaRequests requests) {
        this.queries = queries;
        this.requests = requests;
    }

    @Override
    public boolean supportsOracle() {
        return true;
    }

    @Override
    public BlockDefinition definition() {
        return new BlockDefinition("sathub-area-request", "Process an area in Satellite Hub",
                "Asks Satellite Hub to register and process the area of the report when it is not there yet; the report waits for it", "1.0.0",
                List.of(
                        BlockPort.required("geometry", DataType.GEOMETRY, "area to process; connect report-area.geometry"),
                        BlockPort.optional("name", DataType.STRING, "name of the area in Satellite Hub; connect report-area.label"),
                        BlockPort.optional("days", DataType.NUMBER, "days of images to process, up to today; default 365 (30-1830)")),
                List.of(
                        BlockPort.required("geometry", DataType.GEOMETRY,
                                "the same area; connect it to the sathub-* Blocks, so that they run again when the area is ready"),
                        BlockPort.required("status", DataType.STRING,
                                "REGISTERED (the customer's farms already cover it), QUEUED, CATALOG, ANALYTICS, RETRYING, DONE, FAILED, UNAVAILABLE or PREVIEW"),
                        BlockPort.required("pending", DataType.BOOLEAN, "Satellite Hub is still working; the report completes by itself"),
                        BlockPort.required("preview", DataType.BOOLEAN, "nothing was asked, because this is a preview"),
                        BlockPort.required("failed", DataType.BOOLEAN, "the area could not be processed; message says why"),
                        BlockPort.optional("message", DataType.STRING, "why it failed, in Portuguese"),
                        BlockPort.optional("from", DataType.DATE, "first day asked"),
                        BlockPort.optional("to", DataType.DATE, "last day asked")),
                List.of(
                        DataRequirement.table("gold", "satellite_hub_areas", "id", "agent_uuid", "geom"),
                        DataRequirement.table("gold", "satellite_hub_analytics_values", "area_id")),
                Duration.ofSeconds(45));
    }

    @Override
    public BlockDocs docs() {
        return new BlockDocs("Satellite Hub",
                "Lets a report show the vegetation history of a farm nobody registered in Satellite Hub: it sends the area there and the "
                        + "report completes by itself when the images are processed.",
                List.of(
                        "Checks whether farms registered by the customer already cover at least half of the area; then nothing is asked.",
                        "Otherwise asks Satellite Hub to process the area. The same area and period is never processed twice.",
                        "While Satellite Hub works, the stored execution is WAITING: the result can be read, and this Block and the ones fed by "
                                + "it run again every minute until it is ready."),
                List.of(
                        "geometry: connect report-area.geometry.",
                        "Connect the geometry output (not report-area.geometry) to the sathub-index-series nodes.",
                        "pending, failed and preview choose the text of the section."),
                List.of(
                        "A year of images can take tens of minutes, and Satellite Hub processes one request at a time.",
                        "A preview asks for nothing.",
                        "Needs a Satellite Hub version with area requests and its two workflows granted.",
                        "Only Sentinel-2."),
                "Satellite Hub agent app, through the IS host",
                "{{#<node>.pending}}Em processamento no Satellite Hub{{/<node>.pending}}");
    }

    @Override
    public boolean pending(Map<String, Object> outputs) {
        return outputs != null && Boolean.TRUE.equals(outputs.get("pending"));
    }

    @Override
    public Map<String, Object> execute(Map<String, Object> inputs, ExecutionMetadata metadata) {
        Object geometry = inputs.get("geometry");
        if (registered(geometry)) return out(geometry, "REGISTERED", null, null, null);
        if (metadata == null || metadata.executionId() == null) return out(geometry, "PREVIEW", null, null, null);

        LocalDate to = LocalDate.now(ZoneOffset.UTC);
        int days = inputs.get("days") instanceof Number n ? (int) Math.max(30, Math.min(MAX_DAYS, n.longValue())) : DEFAULT_DAYS;
        Map<String, Object> out;
        try {
            AreaRequests.Answer answer = requests.request(geometry, (String) inputs.get("name"), to.minusDays(days), to);
            out = out(geometry, answer.status(), answer.error(), answer.from(), answer.to());
        } catch (AreaRequests.Refused e) {
            out = out(geometry, "UNAVAILABLE", e.getMessage(), null, null);
        } catch (IOException e) {
            // Satellite Hub may be restarting: the request is repeated in the next round.
            log.warn("[REPORTS] execution={} Satellite Hub: {}", metadata.executionId(), e.getMessage());
            out = out(geometry, "RETRYING", null, null, null);
        }
        if (metadata.lastAttempt() && pending(out)) return out(geometry, "UNAVAILABLE", "o processamento não terminou a tempo", null, null);
        return out;
    }

    private boolean registered(Object geometry) {
        if (queries.isOracle()) {
            Object area = OracleGeometry.param(geometry);
            List<Double> shares = queries.read(Duration.ofSeconds(20),
                    jdbc -> jdbc.queryForList(ORACLE_REGISTERED_SQL, Double.class, area, area));
            return !shares.isEmpty() && shares.get(0) != null && shares.get(0) >= REGISTERED_SHARE;
        }
        String geoJson;
        try {
            geoJson = JSON.writeValueAsString(geometry);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("geometry is not valid GeoJSON", e);
        }
        Double share = queries.read(Duration.ofSeconds(20), jdbc -> jdbc.queryForObject(REGISTERED_SQL, Double.class, geoJson));
        return share != null && share >= REGISTERED_SHARE;
    }

    private static Map<String, Object> out(Object geometry, String status, String message, String from, String to) {
        boolean failed = status.equals("FAILED") || status.equals("UNAVAILABLE");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("geometry", geometry);
        out.put("status", status);
        out.put("pending", List.of("QUEUED", "CATALOG", "ANALYTICS", "RETRYING").contains(status));
        out.put("preview", status.equals("PREVIEW"));
        out.put("failed", failed);
        out.put("message", failed ? message : null);
        out.put("from", from);
        out.put("to", to);
        return out;
    }
}
