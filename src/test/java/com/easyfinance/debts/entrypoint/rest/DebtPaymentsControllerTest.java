package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.GetDebtPaymentPort;
import com.easyfinance.debts.application.port.in.UpdateDebtPaymentPort;
import com.easyfinance.debts.application.port.in.ListDebtPaymentsPort;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.application.response.DebtPaymentResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.PageResponse;
import com.easyfinance.debts.application.response.RegisterDebtPaymentResponse;
import com.easyfinance.shared.infrastructure.error.GlobalExceptionHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DebtPaymentsControllerTest {

    private final RegisterDebtPaymentPort registerDebtPaymentPort = mock(RegisterDebtPaymentPort.class);
    private final com.easyfinance.debts.application.port.in.ReclassifyDebtPaymentCashflowTreatmentPort reclassifyPort = mock(com.easyfinance.debts.application.port.in.ReclassifyDebtPaymentCashflowTreatmentPort.class);
    private final ListDebtPaymentsPort listDebtPaymentsPort = mock(ListDebtPaymentsPort.class);
    private final GetDebtPaymentPort getDebtPaymentPort = mock(GetDebtPaymentPort.class);
    private final UpdateDebtPaymentPort updateDebtPaymentPort = mock(UpdateDebtPaymentPort.class);
    private final CancelDebtPaymentPort cancelDebtPaymentPort = mock(CancelDebtPaymentPort.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new DebtPaymentsController(registerDebtPaymentPort, listDebtPaymentsPort, getDebtPaymentPort, updateDebtPaymentPort, cancelDebtPaymentPort, reclassifyPort))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void registerPaymentDelegates() throws Exception {
        when(registerDebtPaymentPort.registerDebtPayment(any())).thenReturn(new RegisterDebtPaymentResponse(payment(), debt("ACTIVE", new BigDecimal("50000"))));

        mockMvc.perform(post("/api/v1/accounts/1/debts/5/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentType":"INSTALLMENT","capitalAmount":50000,"paymentDate":"2026-05-11","notes":"First"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.payment.amount").value(50000))
                .andExpect(jsonPath("$.debt.remainingAmount").value(50000));
        verify(registerDebtPaymentPort).registerDebtPayment(any());
    }

    @Test
    void patchCashflowTreatmentDelegatesWithTheRequestedTreatmentAndReason() throws Exception {
        when(reclassifyPort.reclassifyCashflowTreatment(any())).thenReturn(new DebtPaymentResponse(
                50L, 1L, 5L, 10L, "INSTALLMENT", new BigDecimal("50000"), new BigDecimal("50000"), BigDecimal.ZERO, "COP",
                LocalDate.of(2026, 5, 11), "First", "ACTIVE", Instant.now(), Instant.now(), false, "ALREADY_WITHHELD"));

        mockMvc.perform(patch("/api/v1/accounts/1/debts/5/payments/50/cashflow-treatment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cashflowTreatment\":\"ALREADY_WITHHELD\",\"reason\":\"Pago descontado directamente de nómina\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cashflowTreatment").value("ALREADY_WITHHELD"))
                .andExpect(jsonPath("$.capitalAmount").value(50000));

        org.mockito.ArgumentCaptor<com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand> captor =
                org.mockito.ArgumentCaptor.forClass(com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand.class);
        verify(reclassifyPort).reclassifyCashflowTreatment(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().accountId()).isEqualTo(1L);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().debtId()).isEqualTo(5L);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().paymentId()).isEqualTo(50L);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().cashflowTreatment()).isEqualTo(com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment.ALREADY_WITHHELD);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().reason()).isEqualTo("Pago descontado directamente de nómina");
    }

    @Test
    void patchCashflowTreatmentRejectsMissingOrUnknownTreatment() throws Exception {
        mockMvc.perform(patch("/api/v1/accounts/1/debts/5/payments/50/cashflow-treatment")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Sin tratamiento\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/accounts/1/debts/5/payments/50/cashflow-treatment")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cashflowTreatment\":\"WHATEVER\",\"reason\":\"Valor inválido\"}"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(reclassifyPort);
    }

    @Test
    void patchCashflowTreatmentMapsBusinessRuleViolationsTo422() throws Exception {
        when(reclassifyPort.reclassifyCashflowTreatment(any())).thenThrow(new com.easyfinance.shared.domain.BusinessRuleViolationException(
                "DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED", "A payment with an active associated expense cannot be marked as already withheld."));

        mockMvc.perform(patch("/api/v1/accounts/1/debts/5/payments/50/cashflow-treatment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cashflowTreatment\":\"ALREADY_WITHHELD\",\"reason\":\"Con gasto asociado\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED"));
    }

    @Test
    void listPaymentsDelegates() throws Exception {
        when(listDebtPaymentsPort.listDebtPayments(any())).thenReturn(new PageResponse<>(List.of(payment()), 0, 20, 1, 1));

        mockMvc.perform(get("/api/v1/accounts/1/debts/5/payments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(50));
    }

    @Test
    void getPaymentDelegates() throws Exception {
        when(getDebtPaymentPort.getDebtPayment(1L, 5L, 50L)).thenReturn(payment());

        mockMvc.perform(get("/api/v1/accounts/1/debts/5/payments/50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(50));
    }

    @Test
    void registerPaymentValidatesRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentType":"INSTALLMENT","capitalAmount":-1,"paymentDate":"2026-05-11"}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerPaymentValidatesNegativeInterestAmount() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentType":"INSTALLMENT","capitalAmount":50000,"interestAmount":-1,"paymentDate":"2026-05-11"}
                                """))
                .andExpect(status().isBadRequest());
    }

    private static DebtPaymentResponse payment() {
        return new DebtPaymentResponse(50L, 1L, 5L, 10L, "INSTALLMENT", new BigDecimal("50000"), new BigDecimal("50000"), BigDecimal.ZERO, "COP", LocalDate.of(2026, 5, 11), "First", "ACTIVE", Instant.now(), Instant.now());
    }

    private static DebtResponse debt(String state, BigDecimal remaining) {
        return new DebtResponse(5L, 1L, 20L, null, "MANUAL", "Loan", null, new BigDecimal("100000"), new BigDecimal("100000"), "COP", remaining, "COP", null, null, null, LocalDate.of(2026, 5, 1), null, state, null, Instant.now(), Instant.now());
    }
}
