package com.easyfinance.automation.infrastructure;

import com.easyfinance.automation.AutomationProperties;
import com.easyfinance.automation.application.McpReviewPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Cliente HTTP interno del MCP: credencial propia, red privada de Docker, sin reintentos. Nada de esto llega al navegador. */
@Component
public class McpReviewClient implements McpReviewPort {

    private static final Logger log = LoggerFactory.getLogger(McpReviewClient.class);
    private static final java.time.Duration READ_TIMEOUT = java.time.Duration.ofSeconds(10);

    private final AutomationProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public McpReviewClient(AutomationProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
    }

    @Override
    public Snapshot fetch(long accountId) {
        try {
            HttpResponse<String> response = http.send(request("/auto/review?account_id=" + URLEncoder.encode(Long.toString(accountId), StandardCharsets.UTF_8))
                    .timeout(READ_TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return Snapshot.of(Snapshot.Status.DISABLED);
            }
            JsonNode body = mapper.readTree(response.body());
            if (response.statusCode() != 200) {
                return Snapshot.of(Snapshot.Status.UNAVAILABLE);
            }
            if (!body.path("configured").asBoolean(false)) {
                return Snapshot.of(Snapshot.Status.DISABLED);
            }
            List<Item> items = new ArrayList<>();
            for (JsonNode n : body.path("items")) {
                items.add(item(n));
            }
            boolean halted = !body.path("halted").isNull() && !body.path("halted").asText("").isBlank() || body.path("killed").asBoolean(false);
            return new Snapshot(Snapshot.Status.ACTIVE, body.path("writeAuthorized").asBoolean(false), halted, items);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Snapshot.of(Snapshot.Status.UNAVAILABLE);
        } catch (IOException | RuntimeException e) {
            log.warn("MCP no disponible para consultar pendientes: {}", e.getClass().getSimpleName());
            return Snapshot.of(Snapshot.Status.UNAVAILABLE);
        }
    }

    @Override
    public Resolution resolve(long accountId, String messageId, String action, String description, String category, boolean remember, String actor) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("account_id", accountId);
        payload.put("message_id", messageId);
        payload.put("action", action);
        payload.put("description", description);
        payload.put("category", category);
        payload.put("remember", remember);
        payload.put("actor", actor);
        try {
            HttpRequest request = request("/auto/review/resolve").timeout(properties.resolveTimeout()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload))).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = mapper.readTree(response.body());
            return switch (response.statusCode()) {
                case 200 -> new Resolution(Resolution.Kind.DONE, text(body, "state"), text(body, "reason"));
                case 404 -> new Resolution(Resolution.Kind.NOT_FOUND, null, null);
                case 409 -> new Resolution(Resolution.Kind.IN_PROGRESS, null, null);
                case 422 -> new Resolution(Resolution.Kind.REJECTED, null, text(body, "error"));
                case 401, 400 -> new Resolution(Resolution.Kind.UNAVAILABLE, null, null);
                default -> new Resolution(Resolution.Kind.UNCERTAIN, null, "HTTP_" + response.statusCode());
            };
        } catch (ConnectException | HttpConnectTimeoutException e) {
            return new Resolution(Resolution.Kind.UNAVAILABLE, null, null);          // la solicitud no llegó a enviarse
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Resolution(Resolution.Kind.UNCERTAIN, null, "INTERRUPTED");
        } catch (IOException | RuntimeException e) {                                  // timeout de lectura o respuesta ilegible: se envió, no se verificó
            log.warn("Resultado incierto al aclarar un pendiente del MCP: {}", e.getClass().getSimpleName());
            return new Resolution(Resolution.Kind.UNCERTAIN, null, "TIMEOUT_OR_UNREADABLE");
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(properties.url().replaceAll("/+$", "") + path)).header("Authorization", "Bearer " + properties.reviewToken());
    }

    private static Item item(JsonNode n) {
        List<String> categories = new ArrayList<>();
        n.path("allowedCategories").forEach(c -> categories.add(c.asText()));
        String amount = text(n, "amount");
        String date = text(n, "date");
        return new Item(text(n, "messageId"), text(n, "kind"), date == null ? null : LocalDate.parse(date), amount == null ? null : new BigDecimal(amount),
                n.path("description").asText(""), text(n, "suggestedCategory"), categories, number(n, "participantId"), number(n, "paymentMethodId"),
                number(n, "financialAccountId"), n.path("reason").asText(""), n.path("canRegister").asBoolean(false));
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private static Long number(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asLong();
    }
}
