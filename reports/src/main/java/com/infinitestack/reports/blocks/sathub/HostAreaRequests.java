package com.infinitestack.reports.blocks.sathub;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** {@link AreaRequests} through the host's plugin-to-plugin port, authenticated like {@code HostWorkflowClient}. */
@Component
public class HostAreaRequests implements AreaRequests {

    static final String PATH = "/api/extensions/internal/plugins/satellite-hub/api/area-requests";

    private final RestClient http;
    private final String pluginId;
    private final String token;
    private final ObjectMapper json = new ObjectMapper();

    public HostAreaRequests(@Value("${infinitestack.host.base-url:http://127.0.0.1:8081}") String hostBaseUrl,
                            @Value("${infinitestack.plugin.runtime-id:reports}") String pluginId,
                            @Value("${infinitestack.plugin.internal-token:}") String token) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(hostBaseUrl).requestFactory(factory).build();
        this.pluginId = pluginId;
        this.token = token;
    }

    @Override
    public Answer request(Object geometry, String name, LocalDate from, LocalDate to) throws IOException, Refused {
        if (token == null || token.isBlank()) throw new Refused("o Reports está rodando fora do InfiniteStack");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("geometry", geometry);
        body.put("name", name);
        body.put("from", from.toString());
        body.put("to", to.toString());
        try {
            String answer = http.post().uri(PATH).contentType(MediaType.APPLICATION_JSON)
                    .header("X-IS-Plugin-Id", pluginId).header("X-IS-Plugin-Internal-Token", token)
                    .body(json.writeValueAsString(body)).retrieve().body(String.class);
            JsonNode node = json.readTree(answer == null ? "{}" : answer);
            String status = node.path("status").asText("");
            if (status.isEmpty()) throw new IOException("unexpected answer from Satellite Hub");
            return new Answer(status, text(node, "from"), text(node, "to"), text(node, "error"));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status >= 500) throw new IOException("Satellite Hub answered " + status, e);
            throw new Refused(switch (status) {
                case 404, 405 -> "o Satellite Hub não está instalado ou é de uma versão que não recebe pedidos do Reports";
                case 401, 403 -> "o InfiniteStack não permite que o Reports chame o Satellite Hub";
                default -> reason(e.getResponseBodyAsString(), status);
            });
        } catch (RestClientException e) {
            throw new IOException("could not reach Satellite Hub: " + e.getMessage(), e);
        }
    }

    private String reason(String body, int status) {
        try {
            String error = json.readTree(body).path("error").asText("");
            if (!error.isBlank()) return error;
        } catch (JsonProcessingException e) {
            // not JSON: the status says what there is to say
        }
        return "o Satellite Hub recusou o pedido (" + status + ")";
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).isNull() || node.path(field).isMissingNode() ? null : node.path(field).asText();
    }
}
