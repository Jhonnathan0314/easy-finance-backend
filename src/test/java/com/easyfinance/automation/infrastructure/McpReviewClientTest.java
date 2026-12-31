package com.easyfinance.automation.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.easyfinance.automation.AutomationProperties;
import com.easyfinance.automation.application.McpReviewPort.Resolution;
import com.easyfinance.automation.application.McpReviewPort.Snapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class McpReviewClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private McpReviewClient start(java.util.function.BiConsumer<com.sun.net.httpserver.HttpExchange, byte[]> handler, Duration resolveTimeout) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            handler.accept(ex, body);
        });
        server.start();
        return client("http://127.0.0.1:" + server.getAddress().getPort(), resolveTimeout);
    }

    private static McpReviewClient client(String url, Duration resolveTimeout) {
        return new McpReviewClient(new AutomationProperties(url, "secreto", Duration.ofSeconds(1), resolveTimeout), new ObjectMapper());
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) {
        try {
            byte[] b = json.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void parsesTheQueueAndSendsOnlyTheServerSideCredential() throws Exception {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<String> query = new AtomicReference<>();
        var c = start((ex, body) -> {
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            query.set(ex.getRequestURI().toString());
            reply(ex, 200, """
                    {"configured":true,"accountId":1,"mode":"live","killed":false,"halted":null,"writeAuthorized":true,"items":[
                    {"messageId":"m1","kind":"EXPENSE","date":"2026-12-26","amount":"12000","description":"TIENDA","suggestedCategory":null,
                     "allowedCategories":["COMIDA"],"participantId":1,"paymentMethodId":6,"financialAccountId":null,"reason":"NEW_MERCHANT_OR_PAYEE","canRegister":true}]}""");
        }, Duration.ofSeconds(2));

        Snapshot s = c.fetch(1L);

        assertThat(auth.get()).isEqualTo("Bearer secreto");
        assertThat(query.get()).isEqualTo("/auto/review?account_id=1");
        assertThat(s.status()).isEqualTo(Snapshot.Status.ACTIVE);
        assertThat(s.writeAuthorized()).isTrue();
        assertThat(s.halted()).isFalse();
        assertThat(s.items()).singleElement().satisfies(i -> {
            assertThat(i.amount()).isEqualByComparingTo("12000");
            assertThat(i.allowedCategories()).containsExactly("COMIDA");
            assertThat(i.paymentMethodId()).isEqualTo(6L);
        });
    }

    @Test
    void distinguishesDisabledFromUnavailable() throws Exception {
        var notFound = start((ex, body) -> reply(ex, 404, "{\"error\":\"NOT_FOUND\"}"), Duration.ofSeconds(2));
        assertThat(notFound.fetch(2L).status()).isEqualTo(Snapshot.Status.DISABLED);
        server.stop(0);
        var down = client("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(1));
        assertThat(down.fetch(1L).status()).isEqualTo(Snapshot.Status.UNAVAILABLE);
        var unauthorized = start((ex, body) -> reply(ex, 401, "{\"error\":\"UNAUTHORIZED\"}"), Duration.ofSeconds(2));
        assertThat(unauthorized.fetch(1L).status()).isEqualTo(Snapshot.Status.UNAVAILABLE);
    }

    @Test
    void aTimeoutAfterSendingIsUncertainAndIsNeverRetried() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        var c = start((ex, body) -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "{\"state\":\"REGISTERED\"}");
        }, Duration.ofMillis(300));

        Resolution r = c.resolve(1L, "m1", "register", "Tienda", "COMIDA", false, "user:7");

        assertThat(r.kind()).isEqualTo(Resolution.Kind.UNCERTAIN);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void mapsMcpAnswersAndSendsTheActor() throws Exception {
        AtomicReference<String> sent = new AtomicReference<>();
        var c = start((ex, body) -> {
            sent.set(new String(body, StandardCharsets.UTF_8));
            reply(ex, 422, "{\"error\":\"CATEGORY_NOT_ALLOWED\"}");
        }, Duration.ofSeconds(2));

        Resolution r = c.resolve(1L, "m1", "register", "Tienda", "X", false, "user:7");

        assertThat(r.kind()).isEqualTo(Resolution.Kind.REJECTED);
        assertThat(r.reason()).isEqualTo("CATEGORY_NOT_ALLOWED");
        assertThat(sent.get()).contains("\"actor\":\"user:7\"").contains("\"account_id\":1");
    }

    @Test
    void refusedConnectionMeansNothingWasSent() throws Exception {
        var c = start((ex, body) -> reply(ex, 200, "{}"), Duration.ofSeconds(1));
        server.stop(0);
        assertThat(c.resolve(1L, "m1", "dismiss", "", "", false, "user:7").kind()).isEqualTo(Resolution.Kind.UNAVAILABLE);
    }
}
