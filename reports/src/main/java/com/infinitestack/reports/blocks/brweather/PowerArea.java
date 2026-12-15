package com.infinitestack.reports.blocks.brweather;

import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.INPUT_CTE;
import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.ORACLE_INPUT_CTE;
import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.Q_POWER_CELL;
import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.Q_POWER_DAILY;
import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.oracle;
import static com.infinitestack.reports.blocks.brweather.BrWeatherTables.round;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

import com.infinitestack.reports.engine.block.BlockQueries;
import com.infinitestack.reports.engine.block.OracleGeometry;

/**
 * The NASA POWER cells of an area and their weights, shared by the POWER Blocks: the 0.5 x 0.625
 * degree MERRA-2 cells that touch the area, each weighted by the part of the area inside it (an area
 * on no cell takes the nearest one up to {@link #NEAREST_DEGREES}). Reads the daily table as
 * weighted means per day, a missing value left out of the mean of its day (never counted as zero).
 */
final class PowerArea {

    static final int MAX_CELLS = 60;
    /** Degrees: an area between cells (a point on a border) takes the nearest cell up to this far. */
    static final double NEAREST_DEGREES = 1.0;

    static final String CELLS_SQL = "WITH " + INPUT_CTE + ","
            + " hit AS (SELECT c.lat, c.lon, c.elevation_m,"
            + " ST_Area(ST_Intersection(ST_MakeValid(c.geom), input.geom)::geography) AS weight"
            + " FROM " + Q_POWER_CELL + " c, input WHERE c.valid_to IS NULL AND ST_Intersects(c.geom, input.geom))"
            + " SELECT lat, lon, elevation_m, weight, false AS nearest FROM hit"
            + " UNION ALL SELECT * FROM (SELECT c.lat, c.lon, c.elevation_m, 1.0::double precision, true"
            + " FROM " + Q_POWER_CELL + " c, input WHERE c.valid_to IS NULL AND NOT EXISTS (SELECT 1 FROM hit)"
            + " AND ST_DWithin(c.geom, input.geom, " + NEAREST_DEGREES + ")"
            + " ORDER BY c.geom <-> ST_Centroid(input.geom) LIMIT 1) n"
            + " ORDER BY weight DESC, lat, lon";

    /** {@link #CELLS_SQL} on Oracle, without the nearest cell: {@link #ORACLE_NEAREST_SQL} looks for it when this finds none. Parameter: the area. */
    static final String ORACLE_CELLS_SQL = oracle("WITH " + ORACLE_INPUT_CTE
            + " SELECT c.lat, c.lon, c.elevation_m, c.tile, SDO_GEOM.SDO_AREA(SDO_GEOM.SDO_INTERSECTION(c.geom, input.geom, " + OracleGeometry.TOLERANCE + "), "
            + OracleGeometry.TOLERANCE + ", 'unit=SQ_M') AS weight"
            + " FROM input CROSS JOIN " + Q_POWER_CELL + " c WHERE c.valid_to IS NULL AND SDO_ANYINTERACT(c.geom, input.geom) = 'TRUE'"
            + " ORDER BY weight DESC NULLS LAST, lat, lon");

    /** Oracle measures in metres: {@link #NEAREST_DEGREES} of latitude. Parameter: the area. */
    static final String ORACLE_NEAREST_SQL = oracle("WITH " + ORACLE_INPUT_CTE
            + " SELECT c.lat, c.lon, c.elevation_m, c.tile, 1 AS weight FROM input CROSS JOIN " + Q_POWER_CELL + " c"
            + " WHERE c.valid_to IS NULL AND SDO_WITHIN_DISTANCE(c.geom, input.geom, '" + OracleGeometry.within(NEAREST_DEGREES * 111_195) + "') = 'TRUE'"
            + " ORDER BY " + OracleGeometry.distance("c.geom", "SDO_GEOM.SDO_CENTROID(input.geom, " + OracleGeometry.TOLERANCE + ")")
            + " FETCH FIRST 1 ROW ONLY");

    /** Columns of the daily table and the output name of each. */
    static final Map<String, String> PARAMETERS = linked(
            "t2m", "t2m", "t2m_max", "t2mMax", "t2m_min", "t2mMin", "rh2m", "rh2m", "ws2m", "ws2m",
            "allsky_sfc_sw_dwn", "radiation", "prectotcorr", "precipitation");

    /** {@code %s}: the rows of the cells, then the weighted means. */
    static final String DAILY_SQL = "WITH cells(lat, lon, weight) AS (%s)"
            + " SELECT d.day%s FROM " + Q_POWER_DAILY + " d JOIN cells c ON d.lat = c.lat AND d.lon = c.lon"
            + " WHERE d.valid_to IS NULL AND d.day BETWEEN ? AND ? GROUP BY d.day ORDER BY d.day";

    static final String LATEST_SQL = "WITH cells(lat, lon, weight) AS (%s)"
            + " SELECT max(d.day) FROM " + Q_POWER_DAILY + " d JOIN cells c ON d.lat = c.lat AND d.lon = c.lon WHERE d.valid_to IS NULL";

    /**
     * The weighted means of each window and day on Oracle. There BR Weather has no index on (lat, lon, day),
     * but one on (year, tile): each tile (up to 320 cells) is read once per window, whatever the number of
     * cells of the area. {@code %s}: the rows of the cells, then of the windows, then the weighted means.
     */
    static final String ORACLE_DAILY_SQL = oracle("WITH cells(lat, lon, weight, tile) AS (%s), w(y, f, t) AS (%s), tiles AS (SELECT DISTINCT tile FROM cells)"
            + " SELECT /*+ LEADING(tiles w d c) USE_NL(d) */ w.y, d.day%s FROM tiles CROSS JOIN w"
            + " JOIN " + Q_POWER_DAILY + " d ON d.tile = tiles.tile AND d.year BETWEEN EXTRACT(YEAR FROM w.f) AND EXTRACT(YEAR FROM w.t)"
            + " AND d.day BETWEEN w.f AND w.t AND d.valid_to IS NULL"
            + " JOIN cells c ON c.lat = d.lat AND c.lon = d.lon GROUP BY w.y, d.day ORDER BY w.y, d.day");

    /** {@link #LATEST_SQL} within one year, for the same index. Last parameter: the year. */
    static final String ORACLE_LATEST_SQL = oracle("WITH cells(lat, lon, weight, tile) AS (%s)"
            + " SELECT max(d.day) FROM " + Q_POWER_DAILY + " d JOIN cells c ON d.tile = c.tile AND d.lat = c.lat AND d.lon = c.lon"
            + " WHERE d.valid_to IS NULL AND d.year = ?");

    /** A period labelled with a year, the one it starts in. */
    record Window(int year, LocalDate from, LocalDate to) {}

    /** Output form of the cells: {lat, lon, elevationM, weightPercent}. */
    final List<Map<String, Object>> cells;
    final boolean nearest;
    /** lat, lon, weight of each cell (on Oracle also its tile), in the order of {@link #values}. */
    final List<Object> cellArgs;
    /** The rows of the cells as the body of a CTE. */
    final String values;
    private final boolean oracle;
    /** Weighted mean latitude of the cell centres (for the radiation of ET0). */
    final double latitude;
    /** Weighted mean elevation of the cells, m; null when no cell has one. */
    final Double elevationM;

    private PowerArea(List<Map<String, Object>> cells, boolean nearest, List<Object> cellArgs, String values, boolean oracle,
                      double latitude, Double elevationM) {
        this.cells = cells;
        this.nearest = nearest;
        this.cellArgs = cellArgs;
        this.values = values;
        this.oracle = oracle;
        this.latitude = latitude;
        this.elevationM = elevationM;
    }

    /** The cells of the area, or null when the area is outside the cells BR Weather loaded. */
    static PowerArea find(BlockQueries queries, JdbcTemplate jdbc, Object geometry) {
        Object area = BrWeatherTables.area(queries, geometry);
        boolean oracle = queries.isOracle();
        List<Map<String, Object>> cellRows = jdbc.queryForList(oracle ? ORACLE_CELLS_SQL : CELLS_SQL, area);
        boolean nearest = !oracle && !cellRows.isEmpty() && Boolean.TRUE.equals(cellRows.get(0).get("nearest"));
        if (oracle && cellRows.isEmpty()) {
            cellRows = jdbc.queryForList(ORACLE_NEAREST_SQL, area);
            nearest = true;
        }
        if (cellRows.isEmpty()) return null;
        if (cellRows.size() > MAX_CELLS) {
            throw new IllegalArgumentException("the area touches " + cellRows.size() + " NASA POWER cells; at most " + MAX_CELLS);
        }
        double total = cellRows.stream().mapToDouble(PowerArea::weight).sum();
        List<Map<String, Object>> cells = new ArrayList<>();
        List<Object> cellArgs = new ArrayList<>();
        double latitude = 0;
        double elevation = 0;
        double elevationWeight = 0;
        for (Map<String, Object> row : cellRows) {
            double weight = total > 0 ? weight(row) / total : 1.0 / cellRows.size();
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("lat", round(row.get("lat"), 3));
            cell.put("lon", round(row.get("lon"), 3));
            cell.put("elevationM", round(row.get("elevation_m"), 1));
            cell.put("weightPercent", round(weight * 100, 2));
            cells.add(cell);
            cellArgs.add(row.get("lat"));
            cellArgs.add(row.get("lon"));
            cellArgs.add(weight);
            if (oracle) cellArgs.add(row.get("tile"));
            latitude += ((Number) row.get("lat")).doubleValue() * weight;
            if (row.get("elevation_m") instanceof Number e) {
                elevation += e.doubleValue() * weight;
                elevationWeight += weight;
            }
        }
        String values = oracle
                ? String.join(" UNION ALL ", Collections.nCopies(cellRows.size(),
                        "SELECT CAST(? AS NUMBER(6, 3)), CAST(? AS NUMBER(7, 3)), CAST(? AS BINARY_DOUBLE), CAST(? AS VARCHAR2(255 CHAR)) FROM dual"))
                : "VALUES " + String.join(", ", Collections.nCopies(cellRows.size(), "(?::numeric, ?::numeric, ?::double precision)"));
        return new PowerArea(cells, nearest, cellArgs, values, oracle, latitude, elevationWeight > 0 ? elevation / elevationWeight : null);
    }

    /** 0 when the area only touches the cell. */
    private static double weight(Map<String, Object> row) {
        return row.get("weight") instanceof Number n ? n.doubleValue() : 0;
    }

    /** Latest day loaded for the cells, or null. */
    LocalDate latest(JdbcTemplate jdbc) {
        if (!oracle) return day(jdbc.queryForObject(String.format(LATEST_SQL, values), java.sql.Date.class, cellArgs.toArray()));
        List<Object> args = new ArrayList<>(cellArgs);
        args.add(null);
        for (int year = LocalDate.now().getYear(); year >= BrWeatherTemperatureAnomalyBlock.FIRST_YEAR; year--) {
            args.set(args.size() - 1, year);
            LocalDate latest = day(jdbc.queryForObject(String.format(ORACLE_LATEST_SQL, values), java.sql.Date.class, args.toArray()));
            if (latest != null) return latest;
        }
        return null;
    }

    private static LocalDate day(java.sql.Date value) {
        return value == null ? null : value.toLocalDate();
    }

    /**
     * One map per day with data, oldest first: {date, t2m, t2mMax, t2mMin, rh2m, ws2m, radiation,
     * precipitation}, each the weighted mean rounded to 2 decimals (null when no cell has it).
     */
    List<Map<String, Object>> daily(JdbcTemplate jdbc, LocalDate start, LocalDate end) {
        List<Map<String, Object>> rows;
        if (oracle) {
            rows = oracleDaily(jdbc, List.of(new Window(start.getYear(), start, end)), PARAMETERS.keySet());
        } else {
            List<Object> args = new ArrayList<>(cellArgs);
            args.add(java.sql.Date.valueOf(start));
            args.add(java.sql.Date.valueOf(end));
            rows = jdbc.queryForList(String.format(DAILY_SQL, values, means(PARAMETERS.keySet())), args.toArray());
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", row.get("day").toString());
            PARAMETERS.forEach((column, name) -> day.put(name, round(row.get(column), 2)));
            series.add(day);
        }
        return series;
    }

    /** The weighted means of some columns, {y, day, column...}, on Oracle. */
    List<Map<String, Object>> oracleDaily(JdbcTemplate jdbc, List<Window> windows, Collection<String> columns) {
        List<Object> args = new ArrayList<>(cellArgs);
        for (Window w : windows) args.addAll(List.of(w.year(), java.sql.Date.valueOf(w.from()), java.sql.Date.valueOf(w.to())));
        String rows = String.join(" UNION ALL ", Collections.nCopies(windows.size(), "SELECT CAST(? AS NUMBER(4)), CAST(? AS DATE), CAST(? AS DATE) FROM dual"));
        return jdbc.queryForList(String.format(ORACLE_DAILY_SQL, values, rows, means(columns)), args.toArray());
    }

    /** The mean of each column weighted by the cells that have it. */
    private static String means(Collection<String> columns) {
        StringBuilder means = new StringBuilder();
        for (String column : columns) {
            means.append(", sum(d.").append(column).append(" * c.weight) / nullif(sum(CASE WHEN d.").append(column)
                    .append(" IS NOT NULL THEN c.weight END), 0) AS ").append(column);
        }
        return means.toString();
    }

    /**
     * FAO-56 Penman-Monteith ET0 of a day of {@link #daily} (mm/day, 2 decimals), from the area's
     * means: maximum and minimum temperature, mean relative humidity, wind at 2 m and solar radiation,
     * with the weighted latitude and elevation of the cells (sea level when no cell has an
     * elevation). Null when one of those is missing (often the radiation of the last days).
     */
    Double penmanMonteith(Map<String, Object> day) {
        if (!(day.get("t2mMax") instanceof Double tMax) || !(day.get("t2mMin") instanceof Double tMin)
                || !(day.get("rh2m") instanceof Double rh) || !(day.get("ws2m") instanceof Double u2)
                || !(day.get("radiation") instanceof Double rs)) {
            return null;
        }
        LocalDate date = LocalDate.parse((String) day.get("date"));
        return round(Et0.penmanMonteithRhMean(tMax, tMin, rh, u2, rs, elevationM == null ? 0 : elevationM, latitude,
                date.getDayOfYear()), 2);
    }

    /** Hargreaves ET0 of a day of {@link #daily} (mm/day, 2 decimals); null without both temperatures. */
    Double hargreaves(Map<String, Object> day) {
        if (!(day.get("t2mMax") instanceof Double tMax) || !(day.get("t2mMin") instanceof Double tMin)) return null;
        return round(Et0.hargreaves(tMax, tMin, latitude, LocalDate.parse((String) day.get("date")).getDayOfYear()), 2);
    }

    private static Map<String, String> linked(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }
}
