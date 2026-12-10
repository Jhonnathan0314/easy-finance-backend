package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.UnlinkDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
import com.easyfinance.debts.application.response.DebtPaymentReconciliationResponse;
import com.easyfinance.debts.application.response.ReconciliationAmountsResponse;
import com.easyfinance.debts.application.response.ReconciliationCandidatesResponse;
import com.easyfinance.debts.application.response.ReconciliationDifferencesResponse;
import com.easyfinance.debts.application.response.ReconciliationDuplicateCheckResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.infrastructure.error.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** EF-03 REST contract: DTO shape (amounts, dates, enums, optional fields), validation and error mapping. */
class DebtPaymentReconciliationControllerTest {

    private static final String BASE = "/api/v1/accounts/1/debts/5/payments";
    private final DebtPaymentReconciliationPort port = mock(DebtPaymentReconciliationPort.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new DebtPaymentReconciliationController(port)).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private static ExpenseResponse expense(boolean reconciled) {
        return new ExpenseResponse(9L, 1L, 3L, 4L, null, "Cuota", new BigDecimal("1699633.00"), "COP", LocalDate.of(2026, 5, 22), "PAID", "ACTIVE", "SIMPLE", "IMPORT",
                null, null, Instant.parse("2026-05-22T10:00:00Z"), Instant.parse("2026-05-22T10:00:00Z"),
                reconciled ? 7L : null, reconciled ? "PAYMENT_ONLY" : null, reconciled ? Instant.parse("2026-06-01T10:00:00.123Z") : null, reconciled ? 11L : null);
    }

    private static ReconciliationAmountsResponse amounts() {
        return new ReconciliationAmountsResponse(new BigDecimal("1699442.00"), new BigDecimal("1699442.00"), new BigDecimal("0.00"),
                new BigDecimal("191.00"), new BigDecimal("0.00"), new BigDecimal("1699633.00"));
    }

    private static ReconciliationDifferencesResponse differences() {
        return new ReconciliationDifferencesResponse(new BigDecimal("191.00"), 0, false, true, false);
    }

    @Test
    void candidatesForExistingAndProposedPaymentsSerializeTheSameDto() throws Exception {
        var response = new ReconciliationCandidatesResponse(List.of(), LocalDate.of(2026, 5, 12), LocalDate.of(2026, 6, 1), List.of(
                new ReconciliationCandidatesResponse.Candidate(expense(false), true, List.of(), new BigDecimal("191.00"), 0, false, false, true)));
        when(port.findCandidates(1L, 5L, 7L, null, null)).thenReturn(response);
        when(port.findCandidatesForProposedPayment(eq(1L), eq(5L), any(), eq(LocalDate.of(2026, 4, 1)), eq(LocalDate.of(2026, 6, 1)))).thenReturn(response);

        mockMvc.perform(get(BASE + "/7/reconciliation-candidates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-05-12"))
                .andExpect(jsonPath("$.candidates[0].expense.id").value(9))
                .andExpect(jsonPath("$.candidates[0].expense.expenseDate").value("2026-05-22"))
                .andExpect(jsonPath("$.candidates[0].expense.amount").value(1699633.00))
                .andExpect(jsonPath("$.candidates[0].expense.participantId").doesNotExist())
                .andExpect(jsonPath("$.candidates[0].expense.reconciliationDifferenceTreatment").doesNotExist())
                .andExpect(jsonPath("$.candidates[0].amountDifference").value(191.00))
                .andExpect(jsonPath("$.candidates[0].eligible").value(true));

        mockMvc.perform(get(BASE + "/reconciliation-candidates")
                        .param("paymentDate", "2026-05-22").param("capitalAmount", "394111").param("interestAmount", "1305331").param("from", "2026-04-01").param("to", "2026-06-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates[0].expense.id").value(9));
        ArgumentCaptor<ReconciliationPreviewCommand.ProposedPayment> captor = ArgumentCaptor.forClass(ReconciliationPreviewCommand.ProposedPayment.class);
        verify(port).findCandidatesForProposedPayment(eq(1L), eq(5L), captor.capture(), any(), any());
        assertThat(captor.getValue().capitalAmount().amount()).isEqualByComparingTo("394111");
        assertThat(captor.getValue().interestAmount().amount()).isEqualByComparingTo("1305331");
        assertThat(captor.getValue().paymentDate()).isEqualTo(LocalDate.of(2026, 5, 22));

        mockMvc.perform(get(BASE + "/reconciliation-candidates").param("paymentDate", "2026-05-22")).andExpect(status().isBadRequest()); // capital is required
    }

    @Test
    void previewForAProposedPaymentHasANullPaymentIdAndMapsEnums() throws Exception {
        var preview = new ReconciliationPreviewResponse(1L, 5L, null, 9L,
                new ReconciliationPreviewResponse.PaymentSummary(new BigDecimal("1699442.00"), new BigDecimal("394111.00"), new BigDecimal("1305331.00"), LocalDate.of(2026, 5, 22), 2L, "ACTIVE", "CASH_OUTFLOW", false),
                expense(false), true, List.of(), differences(), List.of("AMOUNT"), List.of("PAYMENT_ONLY", "PAYMENT_PLUS_EXCESS"), true, "PAYMENT_ONLY", amounts(),
                new ReconciliationPreviewResponse.Impact(List.of(), new ReconciliationPreviewResponse.RangeImpact(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
                        LocalDate.of(2026, 5, 22), null, "2026-05", "2026-05", new ReconciliationPreviewResponse.BudgetImpact(false, BigDecimal.ZERO, null, null, "2026-05", null)),
                "abc123");
        when(port.preview(any())).thenReturn(preview);

        mockMvc.perform(post(BASE + "/reconciliation-preview").contentType(MediaType.APPLICATION_JSON).content("""
                        {"expenseId":9,"differenceTreatment":"PAYMENT_ONLY","proposedPayment":{"paymentType":"INSTALLMENT","capitalAmount":394111,"interestAmount":1305331,"paymentDate":"2026-05-22"}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value((Object) null))
                .andExpect(jsonPath("$.differenceTreatment").value("PAYMENT_ONLY"))
                .andExpect(jsonPath("$.allowedTreatments[1]").value("PAYMENT_PLUS_EXCESS"))
                .andExpect(jsonPath("$.amounts.cashDuplicateRemovedAmount").value(1699633.00))
                .andExpect(jsonPath("$.impact.paymentCashDate").value("2026-05-22"))
                .andExpect(jsonPath("$.impact.excessCashDate").value((Object) null))
                .andExpect(jsonPath("$.previewFingerprint").value("abc123"));

        mockMvc.perform(post(BASE + "/reconciliation-preview").contentType(MediaType.APPLICATION_JSON).content("{\"expenseId\":9}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RECONCILIATION_PROPOSED_PAYMENT_REQUIRED"));
        mockMvc.perform(post(BASE + "/7/reconciliation-preview").contentType(MediaType.APPLICATION_JSON).content("{\"differenceTreatment\":\"OTHER\",\"expenseId\":9}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reconcileGetAndUnlinkContracts() throws Exception {
        var reconciliation = new DebtPaymentReconciliationResponse(1L, 5L, 7L, 9L, expense(true), new BigDecimal("1699442.00"), LocalDate.of(2026, 5, 22),
                "PAYMENT_ONLY", Instant.parse("2026-06-01T10:00:00.123Z"), 11L, differences(), amounts());
        when(port.reconcile(any())).thenReturn(reconciliation);
        when(port.getReconciliation(1L, 5L, 7L)).thenReturn(reconciliation);

        mockMvc.perform(put(BASE + "/7/reconciled-expense").contentType(MediaType.APPLICATION_JSON).content("""
                        {"expenseId":9,"reason":"Misma cuota","differenceTreatment":"PAYMENT_ONLY","acknowledgedDifferences":["AMOUNT"],"previewFingerprint":"abc"}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.differenceTreatment").value("PAYMENT_ONLY"))
                .andExpect(jsonPath("$.reconciledAt").value("2026-06-01T10:00:00.123Z"))
                .andExpect(jsonPath("$.expense.reconciliationDifferenceTreatment").value("PAYMENT_ONLY"))
                .andExpect(jsonPath("$.differences.amountDifference").value(191.00))
                .andExpect(jsonPath("$.amounts.recordDifferenceAmount").value(191.00));
        mockMvc.perform(put(BASE + "/7/reconciled-expense").contentType(MediaType.APPLICATION_JSON).content("{\"expenseId\":9,\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest()); // previewFingerprint is mandatory
        mockMvc.perform(get(BASE + "/7/reconciled-expense")).andExpect(status().isOk()).andExpect(jsonPath("$.expenseId").value(9));

        mockMvc.perform(post(BASE + "/7/reconciled-expense/unlink").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Se revierte la conciliación\",\"expenseId\":9,\"reconciledAt\":\"2026-06-01T10:00:00.123Z\"}"))
                .andExpect(status().isNoContent());
        ArgumentCaptor<UnlinkDebtPaymentExpenseCommand> captor = ArgumentCaptor.forClass(UnlinkDebtPaymentExpenseCommand.class);
        verify(port).unlink(captor.capture());
        assertThat(captor.getValue().expectedExpenseId()).isEqualTo(9L);
        assertThat(captor.getValue().expectedReconciledAt()).isEqualTo(Instant.parse("2026-06-01T10:00:00.123Z"));
        mockMvc.perform(post(BASE + "/7/reconciled-expense/unlink").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Sin identidad del vínculo\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicateCheckIsInformationalAndErrorsMapTo409And422() throws Exception {
        when(port.duplicateCheck(1L, 5L, LocalDate.of(2026, 5, 22), new BigDecimal("1699442"))).thenReturn(new ReconciliationDuplicateCheckResponse(List.of(
                new ReconciliationDuplicateCheckResponse.PossibleMatch(expense(false), 1, new BigDecimal("191.00")))));
        mockMvc.perform(get(BASE + "/duplicate-check").param("paymentDate", "2026-05-22").param("amount", "1699442"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.possibleMatches[0].expense.id").value(9))
                .andExpect(jsonPath("$.possibleMatches[0].daysDifference").value(1));

        when(port.reconcile(any())).thenThrow(new ConflictException("RECONCILIATION_PREVIEW_STALE", "stale"));
        mockMvc.perform(put(BASE + "/7/reconciled-expense").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expenseId\":9,\"reason\":\"Misma cuota\",\"previewFingerprint\":\"old\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECONCILIATION_PREVIEW_STALE"));
        org.mockito.Mockito.doThrow(new BusinessRuleViolationException("RECONCILIATION_TREATMENT_REQUIRED", "required")).when(port).reconcile(any());
        mockMvc.perform(put(BASE + "/7/reconciled-expense").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expenseId\":9,\"reason\":\"Misma cuota\",\"previewFingerprint\":\"old\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RECONCILIATION_TREATMENT_REQUIRED"));
    }
}
