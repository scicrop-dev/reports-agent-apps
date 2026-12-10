package com.infinitestack.reports.blocks.sathub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** What Reports sends to the host, and which answers mean "ask again later" (IOException) or "never" (Refused). */
class HostAreaRequestsTest {

    private HttpServer server;
    private int status = 200;
    private String answer = "{}";
    private String received;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            received = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + exchange.getRequestHeaders().getFirst("X-IS-Plugin-Id")
                    + " " + exchange.getRequestHeaders().getFirst("X-IS-Plugin-Internal-Token") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private AreaRequests.Answer ask(String token) throws Exception {
        return new HostAreaRequests("http://127.0.0.1:" + server.getAddress().getPort(), "reports", token)
                .request(Map.of("type", "Polygon"), "Fazenda", LocalDate.parse("2025-01-01"), LocalDate.parse("2026-01-01"));
    }

    @Test
    void sendsTheAreaThroughTheHost() throws Exception {
        answer = "{\"id\":3,\"status\":\"CATALOG\",\"from\":\"2025-01-01\",\"to\":\"2026-01-01\",\"error\":null}";
        assertEquals(new AreaRequests.Answer("CATALOG", "2025-01-01", "2026-01-01", null), ask("secret"));
        assertEquals("POST /api/extensions/internal/plugins/satellite-hub/api/area-requests reports secret "
                + "{\"geometry\":{\"type\":\"Polygon\"},\"name\":\"Fazenda\",\"from\":\"2025-01-01\",\"to\":\"2026-01-01\"}", received);
    }

    @Test
    void tellsTemporaryFromFinalProblems() {
        assertThrows(AreaRequests.Refused.class, () -> ask(""));
        status = 404;
        assertTrue(assertThrows(AreaRequests.Refused.class, () -> ask("t")).getMessage().contains("não está instalado"));
        status = 429;
        answer = "{\"error\":\"limite do dia\"}";
        assertEquals("limite do dia", assertThrows(AreaRequests.Refused.class, () -> ask("t")).getMessage());
        status = 503;
        assertThrows(IOException.class, () -> ask("t"));
        server.stop(0);
        assertThrows(IOException.class, () -> ask("t"));
    }
}
