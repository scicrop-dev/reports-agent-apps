package com.infinitestack.reports.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.infinitestack.reports.engine.DataType;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.ReportBlock;
import com.infinitestack.reports.engine.flow.BlockRun;
import com.infinitestack.reports.execution.Execution;

/**
 * The evidence of one execution (one property) for a technical report, as a ZIP: the PDF, every
 * image and map as its own file, every table as CSV and every geometry as GeoJSON, plus
 * {@code indice.csv}, which says for each file where it came from, the date of the image or layer,
 * when it was queried and the resolution. Built from what the execution stored: nothing runs again,
 * and no report needs to declare anything.
 *
 * <p>CSV in the Brazilian Excel dialect: UTF-8 with BOM, {@code ;} between cells and decimal comma.
 * Each table also carries the source and the query date on every row, so a table copied into a
 * report keeps them.
 */
public final class EvidenceExport {

    static final String INDEX = "indice.csv";
    static final String IMAGES = "imagens/";
    static final String TABLES = "tabelas/";
    static final String LAYERS = "camadas/";
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZONE);
    private static final Set<String> GEOJSON_TYPES = Set.of("Point", "MultiPoint", "LineString", "MultiLineString", "Polygon",
            "MultiPolygon", "GeometryCollection", "Feature", "FeatureCollection");
    private static final List<String> INDEX_HEADER = List.of("Arquivo", "Tipo", "Origem no relatório", "Block", "Fonte",
            "Data da imagem ou camada", "Data da consulta", "Resolução ou escala", "Observação");
    private static final ObjectMapper JSON = new ObjectMapper();
    /** How deep inside object outputs images, layers and tables are looked for. */
    private static final int MAX_DEPTH = 3;

    private EvidenceExport() {}

    /** @param blocks the Block of an id, to read its ports and its source; empty for a Block that no longer exists */
    public static byte[] zip(String reportName, Execution execution, Function<String, Optional<ReportBlock>> blocks, byte[] pdf) {
        Builder builder = new Builder();
        String pdfName = baseName(reportName, execution.id()) + ".pdf";
        builder.add(pdfName, pdf, List.of(pdfName, "PDF", "relatório completo", "-", "este relatório",
                "-", when(execution.finishedAt()), "-", ""));
        for (BlockRun run : execution.blocks()) {
            if (run.status() != BlockRun.Status.COMPLETED || run.outputs() == null) continue;
            builder.node(run, blocks.apply(run.blockId()));
        }
        return builder.finish();
    }

    public static String fileName(String reportName, Long executionId) {
        return baseName(reportName, executionId) + "-evidencias.zip";
    }

    private static String baseName(String reportName, Long executionId) {
        String slug = java.text.Normalizer.normalize(reportName == null ? "" : reportName, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return (slug.isEmpty() ? "relatorio" : slug) + "-" + executionId;
    }

    private static String when(Instant instant) {
        return instant == null ? "-" : WHEN.format(instant);
    }

    /** What every file of one node has in common. */
    private record Origin(String node, String block, String source, String layerDate, String queried, String resolution) {}

    private static final class Builder {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8);
        private final List<List<String>> index = new ArrayList<>();
        /** Content already written, so the same image or geometry passed between nodes is stored once. */
        private final Map<String, String> written = new HashMap<>();

        void node(BlockRun run, Optional<ReportBlock> block) {
            Optional<BlockDefinition> definition = block.map(ReportBlock::definition);
            String source = block.map(ReportBlock::docs).map(BlockDocs::source).filter(s -> s != null && !s.isBlank())
                    .orElse(run.blockId());
            Origin origin = new Origin(run.nodeId(), definition.map(BlockDefinition::name).orElse(run.blockId()), source,
                    dates(run.outputs(), definition), when(run.startedAt()), resolution(run.outputs()));
            for (Map.Entry<String, Object> output : run.outputs().entrySet()) {
                boolean geometry = definition.flatMap(d -> d.output(output.getKey())).map(BlockPort::type)
                        .map(t -> t == DataType.GEOMETRY).orElse(false);
                value(run.nodeId() + "-" + output.getKey(), output.getKey(), output.getValue(), geometry, origin, 0);
            }
        }

        /**
         * One output, or a field inside an object output: a script returns everything inside one object
         * (e.g. skillslab-python's result), and its map is evidence as much as a Block's.
         */
        private void value(String name, String port, Object value, boolean geometry, Origin origin, int depth) {
            String key = port.substring(port.lastIndexOf('.') + 1);
            // A legend only says how a map was drawn: the map itself is the evidence.
            if (value == null || isLegend(key)) return;
            if (value instanceof String text && text.startsWith("data:image/")) {
                image(name, text, origin, port);
            } else if (value instanceof Map<?, ?> map && (geometry || GEOJSON_TYPES.contains(String.valueOf(map.get("type"))))) {
                layer(name, map, origin, port);
            } else if (value instanceof List<?> list && !list.isEmpty() && list.stream().allMatch(r -> r instanceof Map)) {
                table(name, list, origin, port);
            } else if (value instanceof Map<?, ?> map && depth < MAX_DEPTH) {
                for (Map.Entry<?, ?> field : map.entrySet()) {
                    value(name + "-" + field.getKey(), port + "." + field.getKey(), field.getValue(), false, origin, depth + 1);
                }
            }
        }

        /** The DATE outputs of the node: the date of the image, of the layer or of its publication. */
        private static String dates(Map<String, Object> outputs, Optional<BlockDefinition> definition) {
            List<String> found = new ArrayList<>();
            definition.ifPresent(d -> d.outputs().stream().filter(p -> p.type() == DataType.DATE)
                    .forEach(p -> { if (outputs.get(p.name()) != null) found.add(p.name() + " " + outputs.get(p.name())); }));
            return found.isEmpty() ? "-" : String.join(", ", found);
        }

        private static String resolution(Map<String, Object> outputs) {
            return outputs.get("pixelSizeM") instanceof Number n ? cell(n) + " m por pixel" : "-";
        }

        private String image(String name, String dataUrl, Origin origin, String port) {
            int comma = dataUrl.indexOf(',');
            String type = dataUrl.substring("data:image/".length(), Math.max("data:image/".length(), dataUrl.indexOf(';')));
            if (comma < 0 || !dataUrl.substring(0, comma).endsWith(";base64")) return "";
            byte[] content = Base64.getDecoder().decode(dataUrl.substring(comma + 1));
            String file = IMAGES + name + "." + (type.equals("jpeg") ? "jpg" : type.replaceAll("[^a-z0-9]", ""));
            return add(file, content, row(file, "imagem", origin, port));
        }

        @SuppressWarnings("unchecked")
        private void layer(String name, Map<?, ?> geometry, Origin origin, String port) {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("fonte", origin.source());
            properties.put("dataDaConsulta", origin.queried());
            Map<String, Object> out;
            String type = String.valueOf(geometry.get("type"));
            if (type.equals("FeatureCollection")) {
                out = new LinkedHashMap<>((Map<String, Object>) geometry);
                List<Object> features = new ArrayList<>();
                for (Object feature : (List<Object>) geometry.get("features")) features.add(withProperties((Map<String, Object>) feature, properties));
                out.put("features", features);
            } else if (type.equals("Feature")) {
                out = withProperties((Map<String, Object>) geometry, properties);
            } else {
                out = new LinkedHashMap<>();
                out.put("type", "Feature");
                out.put("properties", properties);
                out.put("geometry", geometry);
            }
            String file = LAYERS + name + ".geojson";
            try {
                add(file, JSON.writeValueAsBytes(out), row(file, "camada (GeoJSON, longitude e latitude)", origin, port));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }

        private static Map<String, Object> withProperties(Map<String, Object> feature, Map<String, Object> extra) {
            Map<String, Object> out = new LinkedHashMap<>(feature);
            Map<String, Object> properties = new LinkedHashMap<>();
            if (feature.get("properties") instanceof Map<?, ?> own) own.forEach((k, v) -> properties.put(String.valueOf(k), v));
            extra.forEach(properties::putIfAbsent);
            out.put("properties", properties);
            return out;
        }

        /** One column per field (a nested object becomes "field.sub"), then the source and the query date. */
        private void table(String name, List<?> rows, Origin origin, String port) {
            List<Map<String, Object>> flat = new ArrayList<>();
            List<String> columns = new ArrayList<>();
            int number = 0;
            for (Object row : rows) {
                number++;
                Map<String, Object> cells = new LinkedHashMap<>();
                for (Map.Entry<?, ?> field : ((Map<?, ?>) row).entrySet()) {
                    String key = String.valueOf(field.getKey());
                    Object value = field.getValue();
                    if (value instanceof Map<?, ?> nested && !GEOJSON_TYPES.contains(String.valueOf(nested.get("type")))) {
                        nested.forEach((k, v) -> cells.put(key + "." + k, v));
                    } else if (value instanceof String text && text.startsWith("data:image/")) {
                        cells.put(key, image(name + "-" + number + "-" + key, text, origin, port + "[" + number + "]." + key));
                    } else {
                        cells.put(key, value);
                    }
                }
                cells.keySet().forEach(k -> { if (!columns.contains(k)) columns.add(k); });
                flat.add(cells);
            }
            List<List<String>> lines = new ArrayList<>();
            List<String> header = new ArrayList<>(columns);
            header.add("Fonte");
            header.add("Data da consulta");
            lines.add(header);
            for (Map<String, Object> cells : flat) {
                List<String> line = new ArrayList<>();
                columns.forEach(c -> line.add(cell(cells.get(c))));
                line.add(origin.source());
                line.add(origin.queried());
                lines.add(line);
            }
            String file = TABLES + name + ".csv";
            add(file, csv(lines), row(file, "tabela (CSV)", origin, port));
        }

        private static List<String> row(String file, String kind, Origin origin, String port) {
            return List.of(file, kind, origin.node() + "." + port, origin.block(), origin.source(), origin.layerDate(),
                    origin.queried(), origin.resolution(), "");
        }

        /** Writes the file unless the same content is already there; returns the name it is stored under. */
        private String add(String file, byte[] content, List<String> indexRow) {
            String hash = sha256(content);
            String existing = written.get(hash);
            if (existing != null) return existing;
            written.put(hash, file);
            index.add(indexRow);
            try {
                zip.putNextEntry(new ZipEntry(file));
                zip.write(content);
                zip.closeEntry();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return file;
        }

        byte[] finish() {
            List<List<String>> lines = new ArrayList<>();
            lines.add(INDEX_HEADER);
            lines.addAll(index);
            try {
                zip.putNextEntry(new ZipEntry(INDEX));
                zip.write(csv(lines));
                zip.closeEntry();
                zip.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return bytes.toByteArray();
        }
    }

    /** A value as the Brazilian Excel reads it: decimal comma, "sim"/"não", a list as "a | b". */
    static String cell(Object value) {
        if (value == null) return "";
        if (value instanceof Boolean b) return b ? "sim" : "não";
        if (value instanceof Double || value instanceof Float || value instanceof BigDecimal) {
            return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString().replace('.', ',');
        }
        if (value instanceof List<?> list && list.stream().noneMatch(v -> v instanceof Map || v instanceof List)) {
            return String.join(" | ", list.stream().map(EvidenceExport::cell).toList());
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
            try {
                return value instanceof Map<?, ?> map && GEOJSON_TYPES.contains(String.valueOf(map.get("type")))
                        ? "(geometria)" : JSON.writeValueAsString(value);
            } catch (JsonProcessingException e) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }

    static byte[] csv(List<List<String>> lines) {
        StringBuilder out = new StringBuilder("﻿");
        for (List<String> line : lines) {
            for (int i = 0; i < line.size(); i++) {
                if (i > 0) out.append(';');
                String text = line.get(i) == null ? "" : line.get(i);
                out.append(text.matches("(?s).*[;\"\r\n].*") ? "\"" + text.replace("\"", "\"\"") + "\"" : text);
            }
            out.append("\r\n");
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** How a map was drawn (legend, mapLegend...), not evidence. */
    static boolean isLegend(String port) {
        return port.equals("legend") || port.endsWith("Legend");
    }
}
