package com.infinitestack.reports.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;

import com.infinitestack.reports.engine.DataType;
import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockPort;
import com.infinitestack.reports.engine.block.ExecutionMetadata;
import com.infinitestack.reports.engine.block.ReportBlock;
import com.infinitestack.reports.engine.flow.BlockRun;
import com.infinitestack.reports.execution.Execution;
import com.infinitestack.reports.execution.ExecutionStatus;

class EvidenceExportTest {

    private static final String PNG = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[] {(byte) 0x89, 'P', 'N', 'G'});
    private static final Map<String, Object> POLYGON = Map.of("type", "Polygon", "coordinates",
            List.of(List.of(List.of(-52.0, -12.0), List.of(-51.0, -12.0), List.of(-51.0, -11.0), List.of(-52.0, -12.0))));

    /** A Block like the real ones: an image with its date and resolution, a table, a geometry. */
    static final class Imagery implements ReportBlock {
        @Override public BlockDefinition definition() {
            return new BlockDefinition("test-imagery", "Imagery", "test", "1.0.0", List.of(), List.of(
                    BlockPort.required("map", DataType.STRING, "PNG"),
                    BlockPort.required("acquiredDate", DataType.DATE, "date of the image"),
                    BlockPort.required("pixelSizeM", DataType.NUMBER, "pixel"),
                    BlockPort.required("geometry", DataType.GEOMETRY, "area"),
                    BlockPort.required("items", DataType.ARRAY, "rows"),
                    BlockPort.optional("missing", DataType.STRING, "never present")), List.of(), null);
        }
        @Override public BlockDocs docs() {
            return new BlockDocs("Test", "", List.of(), List.of(), List.of(), "Sentinel-2 L2A (Copernicus/ESA)", "");
        }
        @Override public Map<String, Object> execute(Map<String, Object> inputs, ExecutionMetadata metadata) {
            return Map.of();
        }
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) files.put(e.getName(), in.readAllBytes());
        }
        return files;
    }

    private static BlockRun run(String node, BlockRun.Status status, Map<String, Object> outputs) {
        Instant at = Instant.parse("2026-12-10T13:00:00Z");
        return new BlockRun(0, node, "test-imagery", "1.0.0", status, Map.of(), outputs, null, at, at, 5);
    }

    @Test
    void writesEachEvidenceOnceWithItsSourceAndDates() throws IOException {
        Map<String, Object> outputs = new LinkedHashMap<>();
        outputs.put("map", PNG);
        outputs.put("acquiredDate", "2026-11-06");
        outputs.put("pixelSizeM", 10.0);
        outputs.put("geometry", POLYGON);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", "Terra; A");
        item.put("ha", 1402.11);
        item.put("found", true);
        item.put("scene", Map.of("id", "S2B"));
        item.put("chart", PNG);
        outputs.put("items", List.of(item));
        outputs.put("missing", null);
        outputs.put("mapLegend", List.of(Map.of("name", "limite", "color", "#111111")));
        Map<String, Object> copy = new LinkedHashMap<>(outputs);
        copy.put("items", List.of());
        Execution execution = new Execution(7L, 1, 1, ExecutionStatus.COMPLETED, Map.of(), Map.of(), Map.of(), null, "u",
                Instant.parse("2026-12-10T13:00:00Z"), Instant.parse("2026-12-10T13:00:09Z"), 9000L, null,
                List.of(run("image", BlockRun.Status.COMPLETED, outputs), run("same", BlockRun.Status.COMPLETED, copy),
                        run("failed", BlockRun.Status.FAILED, null)));

        Map<String, byte[]> files = unzip(EvidenceExport.zip("Sobreposições ambientais", execution,
                id -> Optional.of(new Imagery()), "%PDF".getBytes(StandardCharsets.US_ASCII)));

        assertEquals(List.of("sobreposicoes-ambientais-7.pdf", "imagens/image-map.png", "camadas/image-geometry.geojson",
                "tabelas/image-items.csv", "indice.csv"), List.copyOf(files.keySet()), "the same image and geometry of another node are stored once");
        assertEquals("sobreposicoes-ambientais-7-evidencias.zip", EvidenceExport.fileName("Sobreposições ambientais", 7L));

        String table = new String(files.get("tabelas/image-items.csv"), StandardCharsets.UTF_8);
        assertEquals("﻿name;ha;found;scene.id;chart;Fonte;Data da consulta\r\n"
                + "\"Terra; A\";1402,11;sim;S2B;imagens/image-map.png;Sentinel-2 L2A (Copernicus/ESA);10/12/2026 10:00\r\n", table);

        String index = new String(files.get("indice.csv"), StandardCharsets.UTF_8);
        assertTrue(index.contains("imagens/image-map.png;imagem;image.map;Imagery;Sentinel-2 L2A (Copernicus/ESA);acquiredDate 2026-11-06;10/12/2026 10:00;10 m por pixel;"), index);

        String layer = new String(files.get("camadas/image-geometry.geojson"), StandardCharsets.UTF_8);
        assertTrue(layer.startsWith("{\"type\":\"Feature\",\"properties\":{\"fonte\":\"Sentinel-2 L2A (Copernicus/ESA)\""), layer);
    }

    @Test
    void aBlockThatNoLongerExistsStillExportsItsValues() throws IOException {
        Execution execution = new Execution(8L, 1, 1, ExecutionStatus.COMPLETED, Map.of(), Map.of(), Map.of(), null, "u",
                Instant.now(), Instant.now(), 1L, null, List.of(run("old", BlockRun.Status.COMPLETED, Map.of("chart", PNG))));
        Map<String, byte[]> files = unzip(EvidenceExport.zip("", execution, id -> Optional.empty(), new byte[0]));
        assertTrue(files.containsKey("relatorio-8.pdf") && files.containsKey("imagens/old-chart.png"), files.keySet().toString());
    }

    @Test
    void legendsAreNotEvidence() {
        assertTrue(EvidenceExport.isLegend("legend") && EvidenceExport.isLegend("mapLegend"));
        assertFalse(EvidenceExport.isLegend("legendText") || EvidenceExport.isLegend("image"));
    }

    /** A script returns one object: its map and its tables are evidence too. */
    @Test
    void looksInsideObjectOutputs() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("map", PNG);
        result.put("pieces", List.of(Map.of("number", 1, "ha", 2.5)));
        result.put("legend", List.of(Map.of("name", "CAR")));
        result.put("carHa", 10.0);
        Execution execution = new Execution(8L, 1, 1, ExecutionStatus.COMPLETED, Map.of(), Map.of(), Map.of(), null, "u",
                Instant.parse("2026-12-10T13:00:00Z"), Instant.parse("2026-12-10T13:00:09Z"), 9000L, null,
                List.of(run("compare", BlockRun.Status.COMPLETED, Map.of("result", result))));

        Map<String, byte[]> files = unzip(EvidenceExport.zip("Conciliação", execution, id -> Optional.empty(), new byte[] {1}));

        assertEquals(List.of("conciliacao-8.pdf", "imagens/compare-result-map.png", "tabelas/compare-result-pieces.csv", "indice.csv"),
                List.copyOf(files.keySet()));
        assertTrue(new String(files.get("indice.csv"), StandardCharsets.UTF_8).contains(";compare.result.map;"));
    }
}
