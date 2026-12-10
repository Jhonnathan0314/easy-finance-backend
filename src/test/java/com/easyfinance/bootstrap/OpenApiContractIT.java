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

/** Verifies that springdoc publishes the EF-02 and EF-03 contract additions (paths, DTOs, fields, allowed values). */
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

    @Test
    void publishesReconciliationContract() throws Exception {
        JsonNode root = new ObjectMapper().readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(), HttpResponse.BodyHandlers.ofString()).body());
        JsonNode paths = root.path("paths");
        JsonNode schemas = root.path("components").path("schemas");
        String base = "/api/v1/accounts/{accountId}/debts/{debtId}/payments";
        assertThat(paths.path(base + "/{paymentId}/reconciliation-candidates").path("get").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/reconciliation-candidates").path("get").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/{paymentId}/reconciliation-preview").path("post").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/reconciliation-preview").path("post").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/duplicate-check").path("get").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/{paymentId}/reconciled-expense").path("put").isMissingNode()).isFalse();
        assertThat(paths.path(base + "/{paymentId}/reconciled-expense").path("get").isMissingNode()).isFalse();
        JsonNode unlink = paths.path(base + "/{paymentId}/reconciled-expense/unlink").path("post");
        assertThat(unlink.path("responses").has("204")).isTrue();
        assertThat(paths.path(base + "/reconciliation-candidates").path("get").path("parameters").toString())
                .contains("paymentDate").contains("capitalAmount").contains("interestAmount").contains("from").contains("to");

        // responses are DTOs, never application records
        assertThat(paths.path(base + "/{paymentId}/reconciliation-candidates").path("get").path("responses").path("200").toString()).contains("ReconciliationCandidatesResponseDto");
        assertThat(paths.path(base + "/{paymentId}/reconciliation-preview").path("post").path("responses").path("200").toString()).contains("ReconciliationPreviewResponseDto");
        assertThat(paths.path(base + "/{paymentId}/reconciled-expense").path("put").path("responses").path("200").toString()).contains("DebtPaymentReconciliationResponseDto");
        assertThat(paths.path(base + "/duplicate-check").path("get").path("responses").path("200").toString()).contains("ReconciliationDuplicateCheckResponseDto");

        JsonNode reconcile = schemas.path("ReconcileExpenseRequestDto");
        assertThat(reconcile.path("required").toString()).contains("expenseId").contains("previewFingerprint");
        assertThat(reconcile.path("properties").path("differenceTreatment").toString()).contains("PAYMENT_ONLY").contains("PAYMENT_PLUS_EXCESS");
        assertThat(reconcile.path("properties").path("reason").path("description").asText()).contains("trimmed").contains("5 to 500");
        JsonNode unlinkRequest = schemas.path("UnlinkReconciliationRequest");
        assertThat(unlinkRequest.path("required").toString()).contains("expenseId").contains("reconciledAt");
        assertThat(schemas.path("ReconciliationPreviewResponseDto").path("properties").has("previewFingerprint")).isTrue();
        assertThat(schemas.path("ReconciliationPreviewResponseDto").path("properties").path("allowedTreatments").toString()).contains("PAYMENT_PLUS_EXCESS");
        assertThat(schemas.path("ReconciliationCandidatesResponseDto").path("description").toString()).contains("never a confirmed duplicate");
        assertThat(schemas.has("ReconciliationExpenseDto")).isTrue();
        assertThat(schemas.path("RegisterDebtPaymentRequest").path("properties").has("reconcileExpense")).isTrue();
        assertThat(schemas.path("RegisterDebtPaymentRequest").path("required").toString()).doesNotContain("reconcileExpense");
        assertThat(schemas.path("DebtPaymentResponseDto").path("properties").has("reconciledExpenseId")).isTrue();
        assertThat(schemas.path("ExpenseResponseDto").path("properties").has("reconciledDebtPaymentId")).isTrue();

        JsonNode summary = schemas.path("ReconciliationSummaryDto").path("properties");
        for (String field : new String[]{"reconciledExpensesAmount", "cashDuplicateRemovedAmount", "excessPaidAmount", "recordDifferenceAmount", "paymentAboveExpenseAmount"}) {
            assertThat(summary.path(field).path("description").asText()).as(field).isNotBlank();
        }
        assertThat(summary.has("reconciliationDifferenceAmount")).isFalse();
        assertThat(schemas.path("ReconciliationSummaryDto").path("description").asText()).contains("NOT").contains("necessarily additive");
        assertThat(schemas.path("MonthlySummaryResponseDto").path("properties").path("reconciliation").toString()).contains("ReconciliationSummaryDto");
        assertThat(schemas.path("CashflowSummaryResponseDto").path("properties").path("reconciliation").toString()).contains("ReconciliationSummaryDto");
    }

    @Test
    void publishesInterestOnlyAndIdempotencyContract() throws Exception {
        JsonNode root = new ObjectMapper().readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build(), HttpResponse.BodyHandlers.ofString()).body());
        JsonNode schemas = root.path("components").path("schemas");
        assertThat(root.path("paths").path("/api/v1/accounts/{accountId}/debts/{debtId}/capital-movements").path("post").isMissingNode()).isFalse();
        assertThat(root.path("paths").path("/api/v1/accounts/{accountId}/debts/{debtId}/interest-projection").path("get").isMissingNode()).isFalse();
        JsonNode key = schemas.path("RegisterCapitalMovementRequest").path("properties").path("idempotencyKey");
        assertThat(key.path("minLength").asInt()).isEqualTo(8);
        assertThat(key.path("maxLength").asInt()).isEqualTo(100);
        assertThat(schemas.path("RegisterCapitalMovementRequest").path("required").toString()).contains("idempotencyKey");
        // Regresión: los nombres de campo de las respuestas de analítica no pueden cambiar (p. ej. generatedAt truncado).
        for (String[] field : new String[][]{{"MonthlySummaryResponseDto", "generatedAt"}, {"DebtSummaryResponseDto", "installmentExpenseDebtsCount"}, {"DebtAnalyticsResponseDto", "generatedAt"}}) {
            assertThat(schemas.path(field[0]).path("properties").path(field[1]).isMissingNode()).as(field[0] + "." + field[1]).isFalse();
        }
        for (String[] field : new String[][]{{"MonthlySummaryResponseDto", "totalDebtRemaining"}, {"MonthlySummaryResponseDto", "activeDebtsCount"}, {"MonthlySummaryResponseDto", "paidDebtsCount"},
                {"DebtSummaryResponseDto", "totalRemainingBalance"}, {"DebtSummaryResponseDto", "activeDebtsCount"}}) {
            assertThat(schemas.path(field[0]).path("properties").path(field[1]).path("description").asText()).as(field[0] + "." + field[1]).containsAnyOf("CURRENT", "NOW");
        }
        for (String name : new String[]{"remainingAmount", "state"}) {
            assertThat(schemas.path("Debt").path("properties").path(name).path("description").asText()).as("Debt." + name).contains("CURRENT");
        }
        assertThat(schemas.path("Summary").path("properties").path("remainingAmount").path("description").asText()).contains("CURRENT").contains("NOT the balance at the close");
        assertThat(schemas.path("DebtCapitalMovementDto").path("properties").has("idempotencyKey")).isTrue();
        assertThat(schemas.path("CreateManualDebtRequest").path("properties").path("repaymentMode").toString()).contains("STANDARD").contains("INTEREST_ONLY").doesNotContain("SCHEDULED_INSTALLMENTS");
        assertThat(schemas.path("DebtResponseDto").path("properties").path("repaymentMode").toString()).contains("STANDARD").doesNotContain("SCHEDULED_INSTALLMENTS");
    }
}
