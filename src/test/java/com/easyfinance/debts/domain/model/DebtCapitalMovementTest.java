package com.easyfinance.debts.domain.model;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-05: capital movement invariants (synthetic data). */
class DebtCapitalMovementTest {

    private static Money cop(String value) {
        return Money.cop(new BigDecimal(value));
    }

    private static void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test
    void initialPrincipalDefaultsToUnknownPrecisionAndNoCashEffect() {
        DebtCapitalMovement m = DebtCapitalMovement.initialPrincipal(1L, 2L, cop("30000000"), null, null, null);
        assertThat(m.movementType()).isEqualTo(CapitalMovementType.INITIAL_PRINCIPAL);
        assertThat(m.datePrecision()).isEqualTo(CapitalMovementDatePrecision.UNKNOWN);
        assertThat(m.cashEffect()).isEqualTo(CapitalMovementCashEffect.NONE);
        assertThat(m.status()).isEqualTo(CapitalMovementStatus.ACTIVE);
        assertThat(m.movementDate()).isNull();
    }

    @Test
    void additionalDisbursementAcceptsApproximateDatesAndNotes() {
        DebtCapitalMovement m = DebtCapitalMovement.additionalDisbursement(1L, 2L, cop("20000000"), LocalDate.of(2025, 12, 1),
                CapitalMovementDatePrecision.APPROXIMATE, null, "  diciembre 2025  ");
        assertThat(m.movementType()).isEqualTo(CapitalMovementType.ADDITIONAL_DISBURSEMENT);
        assertThat(m.cashEffect()).isEqualTo(CapitalMovementCashEffect.NONE);
        assertThat(m.notes()).isEqualTo("diciembre 2025");
    }

    @Test
    void amountMustBePositive() {
        assertCode(() -> DebtCapitalMovement.additionalDisbursement(1L, 2L, Money.zeroCop(), null, null, null, null), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
        assertCode(() -> DebtCapitalMovement.additionalDisbursement(1L, 2L, null, null, null, null, null), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
        assertCode(() -> DebtCapitalMovement.initialPrincipal(1L, 2L, Money.zeroCop(), null, null, null), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
    }

    @Test
    void exactPrecisionRequiresADate() {
        assertCode(() -> DebtCapitalMovement.additionalDisbursement(1L, 2L, cop("10"), null, CapitalMovementDatePrecision.EXACT, null, null), "CAPITAL_MOVEMENT_DATE_INVALID");
        assertThat(DebtCapitalMovement.additionalDisbursement(1L, 2L, cop("10"), LocalDate.of(2026, 1, 5), CapitalMovementDatePrecision.EXACT, null, null).movementDate())
                .isEqualTo(LocalDate.of(2026, 1, 5));
    }

    @Test
    void cashInflowWithoutMethodAndParticipantIsNotReady() {
        assertCode(() -> DebtCapitalMovement.additionalDisbursement(1L, 2L, cop("10"), LocalDate.of(2026, 1, 5), CapitalMovementDatePrecision.EXACT, CapitalMovementCashEffect.CASH_INFLOW, null),
                "CAPITAL_MOVEMENT_CASH_NOT_READY");
    }

    @Test
    void cashInflowRequiresAnExactDateWhenRestored() {
        assertCode(() -> DebtCapitalMovement.restore(1L, 1L, 2L, CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop("10"), LocalDate.of(2026, 1, 5),
                CapitalMovementDatePrecision.APPROXIMATE, CapitalMovementCashEffect.CASH_INFLOW, CapitalMovementStatus.ACTIVE, null, null), "CAPITAL_MOVEMENT_CASH_NOT_READY");
    }

    @Test
    void onlyActiveAdditionalDisbursementsCanBeCancelled() {
        DebtCapitalMovement initial = DebtCapitalMovement.initialPrincipal(1L, 2L, cop("10"), null, null, null);
        assertCode(initial::cancel, "CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE");
        DebtCapitalMovement additional = DebtCapitalMovement.additionalDisbursement(1L, 2L, cop("10"), null, null, null, null);
        DebtCapitalMovement cancelled = additional.cancel();
        assertThat(cancelled.status()).isEqualTo(CapitalMovementStatus.CANCELLED);
        assertCode(cancelled::cancel, "CAPITAL_MOVEMENT_ALREADY_CANCELLED");
    }

    @Test
    void requiresAccountDebtAndType() {
        assertCode(() -> DebtCapitalMovement.initialPrincipal(null, 2L, cop("10"), null, null, null), "CAPITAL_MOVEMENT_DEBT_REQUIRED");
        assertCode(() -> DebtCapitalMovement.initialPrincipal(1L, null, cop("10"), null, null, null), "CAPITAL_MOVEMENT_DEBT_REQUIRED");
    }
}
