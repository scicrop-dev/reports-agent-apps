package com.infinitestack.reports.engine.flow;

import com.samskivert.mustache.Mustache;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The memory of one execution (MASTER section 11): the report inputs and, per node id, the outputs
 * that node produced. Namespaces keep two Blocks with the same output name apart.
 */
public final class ExecutionContext {

    private final Map<String, Object> inputs;
    private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();

    public ExecutionContext(Map<String, Object> inputs) {
        this.inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
    }

    public Map<String, Object> inputs() {
        return inputs;
    }

    public Map<String, Map<String, Object>> values() {
        return Collections.unmodifiableMap(values);
    }

    void put(String nodeId, Map<String, Object> outputs) {
        values.put(nodeId, Collections.unmodifiableMap(new LinkedHashMap<>(outputs)));
    }

    Object read(Binding binding) {
        if (binding instanceof Binding.Fixed fixed) return fixed.value();
        if (binding instanceof Binding.FromInput input) return inputs.get(input.inputName());
        Binding.FromNode node = (Binding.FromNode) binding;
        Map<String, Object> outputs = values.get(node.nodeId());
        return outputs == null ? null : outputs.get(node.port());
    }

    /** What the template sees: {@code inputs.*}, {@code report.*} and one namespace per node. */
    public Map<String, Object> templateModel(Map<String, Object> report) {
        return templateModel(inputs, values, report);
    }

    public static Map<String, Object> templateModel(Map<String, Object> inputs, Map<String, ? extends Map<String, Object>> values,
                                                    Map<String, Object> report) {
        Map<String, Object> model = new LinkedHashMap<>(values);
        model.put(FlowDefinition.INPUTS, inputs);
        model.put(FlowDefinition.REPORT, report);
        return model;
    }

    /**
     * The {@code report} namespace: name, version, execution number (null in a preview) and when it
     * was generated, formatted for reading (dd/MM/yyyy HH:mm, America/Sao_Paulo) and as ISO-8601.
     * {@code {{#report.number}}...{{/report.number}}} writes the number inside as pt-BR (1.983,76), and
     * {@code {{#report.date}}...{{/report.date}}} an ISO date as dd/MM/yyyy.
     */
    public static Map<String, Object> reportMetadata(String name, int version, Long executionId, java.time.Instant generatedAt) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("name", name);
        report.put("version", version);
        report.put("executionId", executionId);
        report.put("generatedAt", java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                .withZone(java.time.ZoneId.of("America/Sao_Paulo")).format(generatedAt));
        report.put("generatedAtIso", generatedAt.toString());
        report.put("number", NUMBER);
        report.put("date", DATE);
        return report;
    }

    /** 2024-06-01 (also the start of an ISO date-time) as 01/06/2024; any other text goes as it is. */
    static final Mustache.Lambda DATE = (fragment, out) -> {
        String text = fragment.execute().trim();
        java.util.regex.Matcher iso = java.util.regex.Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})").matcher(text);
        out.write(iso.find() ? iso.group(3) + "/" + iso.group(2) + "/" + iso.group(1) + text.substring(iso.end()).replaceFirst("^T.*", "") : text);
    };

    /** Thousands with a dot, up to two decimals with a comma; text that is not a number goes as it is. */
    static final Mustache.Lambda NUMBER = (fragment, out) -> {
        String text = fragment.execute().trim();
        String formatted;
        try {
            DecimalFormat format = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag("pt-BR")));
            double value = text.isEmpty() ? 0 : Double.parseDouble(text);
            // -0.001 would print "-0": a difference that rounds to zero is zero
            formatted = text.isEmpty() ? text : format.format(Math.abs(value) < 0.005 ? 0 : value);
        } catch (NumberFormatException e) {
            formatted = text;
        }
        out.write(formatted);
    };
}
