package com.easyfinance.shared.infrastructure.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.DefaultCorsProcessor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Se expone ÚNICAMENTE {@code Content-Disposition} (además de X-Correlation-Id) para que el navegador lea el nombre del archivo de las exportaciones;
 * orígenes, métodos y cabeceras permitidas permanecen EXACTAMENTE como antes (incluida la guarda anti-regresión de {@code Idempotency-Key}).
 */
class CorsExposedHeadersTest {

    // comportamiento previo, congelado
    private static final List<String> ORIGINS = List.of("http://localhost:4200", "http://127.0.0.1:4200");
    private static final List<String> METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private static final List<String> ALLOWED_HEADERS = List.of("Authorization", "Content-Type", "Accept", "Origin", "Idempotency-Key", "X-Correlation-Id");

    private final CorsProperties properties = new CorsProperties();
    private final CorsConfiguration configuration = (CorsConfiguration) new SecurityConfig().corsConfigurationSource(properties)
            .getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/exports"));

    @Test
    void onlyContentDispositionIsAddedToTheExposedHeaders() {
        assertThat(configuration.getExposedHeaders()).containsExactly("X-Correlation-Id", "Content-Disposition");
        assertThat(configuration.getAllowedOrigins()).containsExactlyElementsOf(ORIGINS);
        assertThat(configuration.getAllowedMethods()).containsExactlyElementsOf(METHODS);
        assertThat(configuration.getAllowedHeaders()).containsExactlyElementsOf(ALLOWED_HEADERS).contains("Idempotency-Key");
        assertThat(configuration.getAllowCredentials()).isTrue();
        assertThat(configuration.getMaxAge()).isEqualTo(3600L);
    }

    @Test
    void actualResponseForAnAllowedOriginExposesOnlyThoseHeaders() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/accounts/1/exports/financial-report");
        request.addHeader("Origin", "http://localhost:4200");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean ok = new DefaultCorsProcessor().processRequest(configuration, request, response);
        assertThat(ok).isTrue();
        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo("http://localhost:4200");
        assertThat(response.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(List.of(response.getHeader("Access-Control-Expose-Headers").split("\\s*,\\s*"))).containsExactlyInAnyOrder("X-Correlation-Id", "Content-Disposition");
    }

    @Test
    void preflightKeepsOriginsMethodsAndHeadersUnchanged() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v1/accounts/1/exports/financial-report");
        request.addHeader("Origin", "http://localhost:4200");
        request.addHeader("Access-Control-Request-Method", "GET");
        request.addHeader("Access-Control-Request-Headers", "Authorization,Content-Type,Idempotency-Key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(new DefaultCorsProcessor().processRequest(configuration, request, response)).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo("http://localhost:4200");
        assertThat(List.of(response.getHeader("Access-Control-Allow-Methods").split("\\s*,\\s*"))).containsExactlyElementsOf(METHODS);
        assertThat(response.getHeader("Access-Control-Allow-Headers").toLowerCase()).contains("idempotency-key");
        assertThat(response.getHeader("Access-Control-Max-Age")).isEqualTo("3600");

        // un origen no permitido sigue rechazado y sin cabeceras CORS
        MockHttpServletRequest foreign = new MockHttpServletRequest("GET", "/api/v1/accounts/1/exports/financial-report");
        foreign.addHeader("Origin", "https://evil.example.com");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        new DefaultCorsProcessor().processRequest(configuration, foreign, denied);
        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(denied.getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(denied.getHeader("Access-Control-Expose-Headers")).isNull();
    }

    @Test
    void deploymentConfigurationDeclaresTheSameExposedHeadersAndKeepsIdempotencyKey() throws Exception {
        String compose = Files.readString(Path.of("docker-compose.yml"));
        String env = Files.readString(Path.of(".env.example"));
        String yml = Files.readString(Path.of("src/main/resources/application.yml"));
        Matcher c = Pattern.compile("CORS_EXPOSED_HEADERS: \\$\\{CORS_EXPOSED_HEADERS:-([^}]*)}").matcher(compose);
        Matcher e = Pattern.compile("(?m)^CORS_EXPOSED_HEADERS=(.*)$").matcher(env);
        Matcher y = Pattern.compile("exposed-headers: \\$\\{CORS_EXPOSED_HEADERS:([^}]*)}").matcher(yml);
        assertThat(c.find() && e.find() && y.find()).isTrue();
        for (String declared : List.of(c.group(1), e.group(1), y.group(1))) {
            assertThat(List.of(declared.split("\\s*,\\s*"))).containsExactly("X-Correlation-Id", "Content-Disposition");
        }
        assertThat(compose).contains("Idempotency-Key");
        assertThat(env).contains("Idempotency-Key");
        assertThat(yml).contains("Idempotency-Key");
    }
}
