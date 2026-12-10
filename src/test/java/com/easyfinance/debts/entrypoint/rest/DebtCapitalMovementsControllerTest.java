package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.CreateManualDebtPort;
import com.easyfinance.debts.application.port.in.GetInterestProjectionPort;
import com.easyfinance.debts.application.port.in.ListCapitalMovementsPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.application.response.DebtCapitalResponse;
import com.easyfinance.debts.application.response.DebtInterestResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.InterestProjectionResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.shared.infrastructure.error.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** EF-05 REST contract: capital movements, interest projection and the new create-debt fields. */
class DebtCapitalMovementsControllerTest {

    private final RegisterCapitalMovementPort registerPort = mock(RegisterCapitalMovementPort.class);
    private final ListCapitalMovementsPort listPort = mock(ListCapitalMovementsPort.class);
    private final CancelCapitalMovementPort cancelPort = mock(CancelCapitalMovementPort.class);
    private final GetInterestProjectionPort projectionPort = mock(GetInterestProjectionPort.class);
    private final CreateManualDebtPort createPort = mock(CreateManualDebtPort.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders
                .standaloneSetup(
                        new DebtCapitalMovementsController(registerPort, listPort, cancelPort),
                        new DebtInterestProjectionController(projectionPort),
                        new DebtsController(createPort, mock(com.easyfinance.debts.application.port.in.ListDebtsPort.class),
                                mock(com.easyfinance.debts.application.port.in.GetDebtPort.class), mock(com.easyfinance.debts.application.port.in.CancelDebtPort.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void registersAnAdditionalDisbursementAndReturnsMovementAndDebt() throws Exception {
        when(registerPort.registerCapitalMovement(any())).thenReturn(new RegisterCapitalMovementResponse(movement(), debt()));

        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"movementType":"ADDITIONAL_DISBURSEMENT","amount":20000000,"movementDate":"2025-12-01","datePrecision":"APPROXIMATE","notes":"diciembre","idempotencyKey":"0b6f5c1e-3d7a-4c11-9a52-7e3f1d2a4b60"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.movement.movementType").value("ADDITIONAL_DISBURSEMENT"))
                .andExpect(jsonPath("$.movement.cashEffect").value("NONE"))
                .andExpect(jsonPath("$.debt.repaymentMode").value("INTEREST_ONLY"))
                .andExpect(jsonPath("$.debt.capital.consistent").value(true))
                .andExpect(jsonPath("$.debt.interest.effectiveAnnualRate").value(0.126825));

        ArgumentCaptor<RegisterCapitalMovementCommand> captor = ArgumentCaptor.forClass(RegisterCapitalMovementCommand.class);
        verify(registerPort).registerCapitalMovement(captor.capture());
        assertThat(captor.getValue().movementType()).isEqualTo(CapitalMovementType.ADDITIONAL_DISBURSEMENT);
        assertThat(captor.getValue().datePrecision()).isEqualTo(CapitalMovementDatePrecision.APPROXIMATE);
        assertThat(captor.getValue().cashEffect()).isEqualTo(CapitalMovementCashEffect.NONE); // default
        assertThat(captor.getValue().amount().amount()).isEqualByComparingTo("20000000");
    }

    @Test
    void validatesTheMovementRequest() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":0,\"idempotencyKey\":\"key-12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementType\":\"BOGUS\",\"amount\":10,\"idempotencyKey\":\"key-12345678\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CAPITAL_MOVEMENT_TYPE_INVALID"));
    }

    @Test
    void idempotentRetryReturns200WithTheExistingMovementAndAFreshRequestReturns201() throws Exception {
        DebtCapitalMovementResponse keyed = new DebtCapitalMovementResponse(7L, 5L, "ADDITIONAL_DISBURSEMENT", new BigDecimal("20000000.00"), "COP", null,
                "UNKNOWN", "NONE", "ACTIVE", null, Instant.now(), "key-12345678");
        when(registerPort.registerCapitalMovement(any())).thenReturn(new RegisterCapitalMovementResponse(keyed, debt(), false), new RegisterCapitalMovementResponse(keyed, debt(), true));
        String body = "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":20000000,\"idempotencyKey\":\" key-12345678 \"}";

        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.movement.idempotencyKey").value("key-12345678"));
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.movement.id").value(7))
                .andExpect(jsonPath("$.debt.id").value(5));
        ArgumentCaptor<RegisterCapitalMovementCommand> captor = ArgumentCaptor.forClass(RegisterCapitalMovementCommand.class);
        verify(registerPort, org.mockito.Mockito.times(2)).registerCapitalMovement(captor.capture());
        assertThat(captor.getValue().idempotencyKey()).isEqualTo("key-12345678"); // trimmed
    }

    @Test
    void anIdempotencyKeyReusedWithDifferentContentIs409AndTheKeyLengthIsValidated() throws Exception {
        when(registerPort.registerCapitalMovement(any())).thenThrow(new com.easyfinance.shared.domain.ConflictException("CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT", "The idempotency key was already used with a different capital movement."));
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":\"key-12345678\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT"));
        for (String key : new String[]{"short", "k".repeat(101)}) {
            mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":\"" + key + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
    }

    @Test
    void theIdempotencyKeyIsRequiredAndAMissingOrBlankOneIsA400ValidationErrorThatWritesNothing() throws Exception {
        String[] bodies = {
                "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10}",
                "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":null}",
                "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":\"\"}",
                "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":\"         \"}",
                "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"idempotencyKey\":\"  abc     \"}" // 10 chars but only 3 once trimmed
        };
        for (String body : bodies) {
            mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.details[0].field").value("idempotencyKey"));
        }
        org.mockito.Mockito.verifyNoInteractions(registerPort); // rejected before any use case: nothing is written
    }

    @Test
    void unknownRepaymentModeOrInterestPeriodIsRejectedWithTheirStableCodes() throws Exception {
        mockMvc.perform(post("/api/v1/accounts/1/debts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Loan\",\"totalAmount\":100000,\"startDate\":\"2026-05-11\",\"repaymentMode\":\"SCHEDULED_INSTALLMENTS\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DEBT_REPAYMENT_MODE_INVALID"));
        mockMvc.perform(post("/api/v1/accounts/1/debts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Loan\",\"totalAmount\":100000,\"startDate\":\"2026-05-11\",\"repaymentMode\":\"INTEREST_ONLY\",\"periodicInterestRate\":0.01,\"interestPeriod\":\"DAILY\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("DEBT_INTEREST_PERIOD_INVALID"));
    }

    @Test
    void listsAndCancelsMovements() throws Exception {
        when(listPort.listCapitalMovements(1L, 5L)).thenReturn(List.of(movement()));
        mockMvc.perform(get("/api/v1/accounts/1/debts/5/capital-movements"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(7));
        mockMvc.perform(post("/api/v1/accounts/1/debts/5/capital-movements/7/cancel"))
                .andExpect(status().isNoContent());
        verify(cancelPort).cancelCapitalMovement(1L, 5L, 7L);
    }

    @Test
    void projectionIsAGetWithOptionalExtraCapital() throws Exception {
        when(projectionPort.getInterestProjection(1L, 5L, new BigDecimal("10000000"))).thenReturn(new InterestProjectionResponse(
                new BigDecimal("50000000.00"), new BigDecimal("0.010000"), new BigDecimal("500000.00"), new BigDecimal("10000000.00"),
                new BigDecimal("40000000.00"), new BigDecimal("400000.00"), new BigDecimal("100000.00")));
        mockMvc.perform(get("/api/v1/accounts/1/debts/5/interest-projection?extraCapital=10000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceAfter").value(40000000.00))
                .andExpect(jsonPath("$.monthlySaving").value(100000.00));
    }

    @Test
    void createDebtAcceptsTheInterestOnlyFields() throws Exception {
        when(createPort.createManualDebt(any())).thenReturn(debt());
        mockMvc.perform(post("/api/v1/accounts/1/debts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Prestamo","totalAmount":30000000,"startDate":"2024-11-23","repaymentMode":"INTEREST_ONLY",
                                 "periodicInterestRate":0.01,"interestPeriod":"MONTHLY","initialPrincipalDatePrecision":"APPROXIMATE"}
                                """))
                .andExpect(status().isCreated());
        ArgumentCaptor<CreateManualDebtCommand> captor = ArgumentCaptor.forClass(CreateManualDebtCommand.class);
        verify(createPort).createManualDebt(captor.capture());
        assertThat(captor.getValue().repaymentMode()).isEqualTo(DebtRepaymentMode.INTEREST_ONLY);
        assertThat(captor.getValue().periodicInterestRate()).isEqualByComparingTo("0.01");
        assertThat(captor.getValue().initialPrincipalDatePrecision()).isEqualTo(CapitalMovementDatePrecision.APPROXIMATE);
    }

    @Test
    void createDebtWithoutTheNewFieldsKeepsTheScheduledMode() throws Exception {
        when(createPort.createManualDebt(any())).thenReturn(debt());
        mockMvc.perform(post("/api/v1/accounts/1/debts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Loan\",\"totalAmount\":100000,\"startDate\":\"2026-05-11\"}"))
                .andExpect(status().isCreated());
        ArgumentCaptor<CreateManualDebtCommand> captor = ArgumentCaptor.forClass(CreateManualDebtCommand.class);
        verify(createPort).createManualDebt(captor.capture());
        assertThat(captor.getValue().repaymentMode()).isEqualTo(DebtRepaymentMode.STANDARD);
        assertThat(captor.getValue().periodicInterestRate()).isNull();
    }

    private static DebtCapitalMovementResponse movement() {
        return new DebtCapitalMovementResponse(7L, 5L, "ADDITIONAL_DISBURSEMENT", new BigDecimal("20000000.00"), "COP", LocalDate.of(2025, 12, 1),
                "APPROXIMATE", "NONE", "ACTIVE", null, Instant.now());
    }

    private static DebtResponse debt() {
        BigDecimal fifty = new BigDecimal("50000000.00");
        return new DebtResponse(5L, 1L, 10L, null, "MANUAL", "Prestamo", null, fifty, fifty, "COP", fifty, "COP", null, null, null,
                LocalDate.of(2024, 11, 23), null, "ACTIVE", null, Instant.now(), Instant.now(), "INTEREST_ONLY", new BigDecimal("0.010000"), "MONTHLY", null,
                new DebtInterestResponse(new BigDecimal("500000.00"), new BigDecimal("0.120000"), new BigDecimal("0.126825"), BigDecimal.ZERO.setScale(2), 0, null),
                new DebtCapitalResponse(new BigDecimal("30000000.00"), new BigDecimal("20000000.00"), fifty, BigDecimal.ZERO.setScale(2), fifty, true));
    }
}
