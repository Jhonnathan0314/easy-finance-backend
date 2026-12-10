package com.easyfinance.bootstrap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies that springdoc publishes the EF-02 contract additions (fields, allowed values, default). */
@SpringBootTest(classes = EasyFinanceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class OpenApiContractIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Test
    void publishesCashflowTreatmentContract() throws Exception {
        JsonNode root = new ObjectMapper().readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(), HttpResponse.BodyHandlers.ofString()).body());
        JsonNode schemas = root.path("components").path("schemas");
        JsonNode patch = root.path("paths").path("/api/v1/accounts/{accountId}/debts/{debtId}/payments/{paymentId}/cashflow-treatment").path("patch");
        assertThat(patch.isMissingNode()).isFalse();
        JsonNode reclassify = schemas.path("ReclassifyDebtPaymentCashflowTreatmentRequest");
        assertThat(reclassify.path("properties").path("cashflowTreatment").toString()).contains("ALREADY_WITHHELD");
        assertThat(reclassify.path("properties").path("reason").toString()).contains("\"minLength\":5").contains("\"maxLength\":500");
        assertThat(reclassify.path("required").toString()).contains("cashflowTreatment");

        JsonNode request = schemas.path("RegisterDebtPaymentRequest").path("properties").path("cashflowTreatment");
        assertThat(request.isMissingNode()).isFalse();
        assertThat(request.toString()).contains("CASH_OUTFLOW").contains("ALREADY_WITHHELD").contains("DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED");
        assertThat(schemas.path("RegisterDebtPaymentRequest").path("required").toString()).doesNotContain("cashflowTreatment");

        assertThat(schemas.path("DebtPaymentResponseDto").path("properties").path("cashflowTreatment").toString()).contains("ALREADY_WITHHELD");
        assertThat(schemas.path("MonthlySummaryResponseDto").path("properties").path("netCashBalance").toString()).contains("NOT a real bank balance");
        assertThat(schemas.path("MonthlySummaryResponseDto").path("properties").path("netBalance").toString()).contains("ALL active expenses");
        assertThat(schemas.path("CashflowSummaryResponseDto").path("properties").path("totalDebtPaymentAlreadyWithheld").toString()).contains("already withheld");
    }
}
