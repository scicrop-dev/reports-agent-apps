package com.infinitestack.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.infinitestack.reports.engine.block.BlockDefinition;
import com.infinitestack.reports.engine.block.BlockDocs;
import com.infinitestack.reports.engine.block.BlockRegistry;
import com.infinitestack.reports.engine.block.ReportBlock;
import com.infinitestack.reports.readymade.ReadyMadeCatalog;

/**
 * The panel speaks English, Portuguese and Spanish, and the English text is the key of its
 * translations (static/app/texts.js). A text with no row shows in English in the middle of a
 * Portuguese screen, and nothing else fails: this test is what notices it. It covers the page, the
 * scripts, the documentation of every Block, the ready-made reports and the messages of the server.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unreachable",
        "infinitestack.plugin.internal-token="})
class TextsTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path APP = RESOURCES.resolve("static/app");
    private static final Path JAVA = Path.of("src/main/java");

    /**
     * Classes whose messages stay in English: details of image files and formulas, shown inside a
     * message that is translated, and errors of the configuration, which go to the log at startup.
     */
    private static final Set<String> TECHNICAL = Set.of("EarthSearchClient.java", "HttpCogReader.java", "HttpRangeFetcher.java",
            "IndexFormula.java", "Palette.java", "Raster.java", "Utm.java",
            "AppSchema.java", "BlockRegistry.java", "DestinationDbProperties.java", "ReadyMadeCatalog.java");

    @Autowired BlockRegistry registry;
    @Autowired ReadyMadeCatalog readyMade;

    @Test
    void everyRowHasTheThreeLanguagesAndTheSamePlaceholders() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String file : List.of("messages.js", "messages-server.js", "messages-blocks.js", "messages-ready-made.js")) {
            Set<String> seen = new TreeSet<>();
            for (List<String> row : rows(file)) {
                String key = row.get(0);
                if (row.size() < 3) {
                    problems.add(file + ": a language is missing: " + key);
                    continue;
                }
                if (!seen.add(key)) problems.add(file + ": repeated: " + key);
                for (String text : row) if (text.isBlank()) problems.add(file + ": blank text: " + key);
                Pattern fixed = file.equals("messages-blocks.js") ? Pattern.compile("\\{\\{[^{}]*}}|<node>") : Pattern.compile("\\{\\w+}");
                for (int i = 1; i < 3; i++) {
                    if (!found(fixed, key).equals(found(fixed, row.get(i)))) {
                        problems.add(file + ": placeholders differ: " + key + " / " + row.get(i));
                    }
                }
            }
        }
        assertNone(problems);
    }

    @Test
    void theTextsOfThePageAreTranslated() throws IOException {
        Set<String> known = keys("messages.js");
        known.add("template.help"); // registered as HTML, outside the rows
        Set<String> missing = new TreeSet<>();
        for (String page : List.of("isp-index.html", "isp-support.html")) {
            String html = Files.readString(RESOURCES.resolve("templates").resolve(page));
            Matcher attribute = Pattern.compile("data-i18n(?:-html|-placeholder|-title|-aria)?=(?:\"([^\"]*)\"|'([^']*)')").matcher(html);
            while (attribute.find()) {
                String key = attribute.group(1) != null ? attribute.group(1) : attribute.group(2);
                key = key.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
                if (!known.contains(key)) missing.add(page + ": " + key);
            }
            calls(html).stream().filter(key -> !known.contains(key)).forEach(key -> missing.add(page + ": " + key));
        }
        for (String script : List.of("api.js", "flow-editor.js", "flow-graph.js", "geo-file.js", "reports.js")) {
            calls(Files.readString(APP.resolve(script))).stream()
                    .filter(key -> !known.contains(key)).forEach(key -> missing.add(script + ": " + key));
        }
        assertNone(missing);
    }

    @Test
    void theDocumentationOfTheBlocksIsTranslated() throws IOException {
        Set<String> known = keys("messages-blocks.js");
        known.addAll(keys("messages.js"));
        Set<String> missing = new TreeSet<>();
        assertTrue(registry.all().size() > 20, "the real Blocks are expected here");
        for (ReportBlock block : registry.all()) {
            BlockDefinition definition = block.definition();
            BlockDocs docs = block.docs();
            List<String> texts = new ArrayList<>(List.of(definition.name(), definition.description()));
            definition.inputs().forEach(port -> texts.add(port.description()));
            definition.outputs().forEach(port -> texts.add(port.description()));
            texts.add(docs.category());
            texts.add(docs.summary());
            texts.addAll(docs.howItWorks());
            texts.addAll(docs.connect());
            texts.addAll(docs.limitations());
            texts.add(docs.source());
            texts.stream().filter(text -> text != null && !text.isBlank() && !known.contains(text))
                    .forEach(text -> missing.add(definition.id() + ": " + text));
        }
        assertNone(missing);
    }

    @Test
    void theReadyMadeReportsAreTranslated() throws IOException {
        Set<String> known = keys("messages-ready-made.js");
        Set<String> missing = new TreeSet<>();
        readyMade.all().forEach(report -> {
            List<String> texts = new ArrayList<>(List.of(report.name(), report.description(), report.category()));
            report.inputs().forEach(input -> texts.add(input.label()));
            texts.stream().filter(text -> text != null && !text.isBlank() && !known.contains(text))
                    .forEach(text -> missing.add(report.id() + ": " + text));
        });
        assertNone(missing);
    }

    /**
     * Rebuilds each message from the code ("Report " + id + " not found" is "Report § not found") and
     * looks for it in the catalog of the server.
     */
    @Test
    void theMessagesOfTheServerAreTranslated() throws IOException {
        List<Pattern> catalog = new ArrayList<>();
        for (List<String> row : rows("messages-server.js")) {
            StringBuilder regex = new StringBuilder();
            for (String piece : row.get(0).split("\\{\\d}", -1)) {
                regex.append(regex.isEmpty() ? "" : "[\\s\\S]*?").append(Pattern.quote(piece));
            }
            catalog.add(Pattern.compile(regex.toString()));
        }
        Pattern opening = Pattern.compile("(?:problems\\.add|ApiException\\.\\w+|new (?:IllegalArgument|IllegalState|Pdf|IO|UncheckedIO)Exception)\\(");
        Set<String> missing = new TreeSet<>();
        try (Stream<Path> files = Files.walk(JAVA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (TECHNICAL.contains(name)) continue;
                String code = Files.readString(file);
                Matcher call = opening.matcher(code);
                while (call.find()) {
                    for (String message : firstArgument(code, call.end())) {
                        if (message.replace("§", "").isBlank()) continue;
                        if (catalog.stream().noneMatch(p -> p.matcher(message).matches())) missing.add(name + ": " + message);
                    }
                }
            }
        }
        assertNone(missing);
    }

    private static void assertNone(Collection<String> problems) {
        assertEquals("", String.join("\n", problems), "add these texts to static/app/messages*.js");
    }

    private static List<String> found(Pattern pattern, String text) {
        return pattern.matcher(text).results().map(MatchResult::group).sorted().toList();
    }

    private static Set<String> keys(String file) throws IOException {
        Set<String> keys = new TreeSet<>();
        rows(file).forEach(row -> keys.add(row.get(0)));
        return keys;
    }

    /** The rows of a messages file: each is an array of string literals inside the outer array. */
    private static List<List<String>> rows(String file) throws IOException {
        String code = Files.readString(APP.resolve(file));
        List<List<String>> rows = new ArrayList<>();
        List<String> row = null;
        int depth = 0;
        for (int i = code.indexOf("([") + 1; i < code.length(); i++) {
            char c = code.charAt(i);
            if (code.startsWith("//", i)) i = code.indexOf('\n', i);
            else if (c == '[' && ++depth == 2) row = new ArrayList<>();
            else if (c == ']' && depth-- == 2) rows.add(row);
            else if (c == '"' || c == '\'') {
                int end = endOfLiteral(code, i);
                row.add(unescape(code.substring(i + 1, end)));
                i = end;
            }
            if (c == ']' && depth == 0) break;
        }
        assertTrue(rows.size() > 10, file);
        return rows;
    }

    /** First argument of t('...') calls; a computed key is the responsibility of the list it comes from. */
    private static Set<String> calls(String code) {
        Set<String> keys = new TreeSet<>();
        Matcher call = Pattern.compile("(?<![\\w.])(?:I18N\\.)?t\\(\\s*(?=['\"])").matcher(code);
        while (call.find()) {
            keys.add(unescape(code.substring(call.end() + 1, endOfLiteral(code, call.end()))));
        }
        return keys;
    }

    /** The message given as first argument, '§' in place of each value; two messages when it is "a ? b : c". */
    private static List<String> firstArgument(String code, int start) {
        List<String> messages = new ArrayList<>();
        StringBuilder message = new StringBuilder();
        boolean value = false;
        int depth = 0;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '"') {
                int end = endOfLiteral(code, i);
                if (depth == 0) {
                    if (value) message.append('§');
                    value = false;
                    message.append(unescape(code.substring(i + 1, end)));
                } else value = true;
                i = end;
            } else if (c == '\'') {
                i = endOfLiteral(code, i);
                value = true;
            } else if (c == '(' || c == '[' || c == '{') depth++;
            else if (depth > 0 && (c == ')' || c == ']' || c == '}')) depth--;
            else if (depth == 0 && (c == ')' || c == ',')) break;
            else if (depth == 0 && (c == '?' || c == ':')) {
                if (c == ':') messages.add(value ? message.append('§').toString() : message.toString());
                message.setLength(0);
                value = false;
            }
            else if (c != '+' && !Character.isWhitespace(c)) value = true;
        }
        messages.add(value ? message.append('§').toString() : message.toString());
        return messages;
    }

    private static int endOfLiteral(String code, int start) {
        char quote = code.charAt(start);
        int i = start + 1;
        while (code.charAt(i) != quote) i += code.charAt(i) == '\\' ? 2 : 1;
        return i;
    }

    private static String unescape(String literal) {
        return literal.replace("\\n", "\n").replaceAll("\\\\(.)", "$1");
    }
}
