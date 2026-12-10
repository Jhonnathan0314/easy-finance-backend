package com.easyfinance.debts.domain.model;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-05: INTEREST_ONLY mode of the Debt aggregate (synthetic data). */
class DebtInterestOnlyTest {

    private static final BigDecimal ONE_PERCENT = new BigDecimal("0.01");

    private static Money cop(String value) {
        return Money.cop(new BigDecimal(value));
    }

    private static Debt interestOnly(String total, BigDecimal rate) {
        return Debt.createInterestOnly(1L, 10L, "Préstamo sintético", null, cop(total), LocalDate.of(2024, 11, 23), null, null, rate, null, null);
    }

    private static void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test
    void createsAnOpenDebtWithoutTermInstallmentsOrScheduleAndDefaultsThePeriodToMonthly() {
        Debt debt = interestOnly("50000000", ONE_PERCENT);

        assertThat(debt.repaymentMode()).isEqualTo(DebtRepaymentMode.INTEREST_ONLY);
        assertThat(debt.sourceType()).isEqualTo(DebtSourceType.MANUAL);
        assertThat(debt.installmentCount()).isNull();
        assertThat(debt.installmentAmount()).isNull();
        assertThat(debt.endDate()).isNull();
        assertThat(debt.interestPeriod()).isEqualTo(DebtInterestPeriod.MONTHLY);
        assertThat(debt.periodicInterestRate()).isEqualByComparingTo("0.010000");
        assertThat(debt.totalAmount()).isEqualTo(cop("50000000"));
        assertThat(debt.scheduledTotalAmount()).isEqualTo(debt.totalAmount());
        assertThat(debt.remainingBalance()).isEqualTo(debt.totalAmount());
        assertThat(debt.state()).isEqualTo(DebtState.ACTIVE);
    }

    @Test
    void dueDateIsOptionalAndBecomesTheEndDate() {
        Debt debt = Debt.createInterestOnly(1L, 10L, "Préstamo", null, cop("1000"), LocalDate.of(2026, 1, 1), LocalDate.of(2030, 1, 1), null, ONE_PERCENT, DebtInterestPeriod.MONTHLY, LocalDate.of(2024, 6, 1));
        assertThat(debt.endDate()).isEqualTo(LocalDate.of(2030, 1, 1));
        assertThat(debt.originatedOn()).isEqualTo(LocalDate.of(2024, 6, 1));
    }

    @ParameterizedTest
    @CsvSource({"0", "-0.01", "1.000001", "2", "0.0123456"})
    void rejectsInvalidRates(String rate) {
        assertCode(() -> interestOnly("1000", new BigDecimal(rate)), "DEBT_INTEREST_RATE_INVALID");
    }

    @Test
    void rejectsNullRate() {
        assertCode(() -> interestOnly("1000", null), "DEBT_INTEREST_RATE_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"0.000001", "0.5", "1", "0.010000", "0.0125"})
    void acceptsRatesBetweenZeroExclusiveAndOneInclusive(String rate) {
        assertThat(interestOnly("1000", new BigDecimal(rate)).periodicInterestRate()).isEqualByComparingTo(rate);
    }

    @Test
    void restoreRejectsInstallmentsInInterestOnlyMode() {
        assertCode(() -> Debt.restore(1L, 1L, 10L, null, DebtSourceType.MANUAL, "D", null, cop("1000"), cop("1000"), cop("1000"), 12, null,
                LocalDate.of(2026, 1, 1), null, DebtState.ACTIVE, null, null, null, DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, DebtInterestPeriod.MONTHLY, null),
                "DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED");
        assertCode(() -> Debt.restore(1L, 1L, 10L, null, DebtSourceType.MANUAL, "D", null, cop("1000"), cop("1000"), cop("1000"), null, cop("100"),
                LocalDate.of(2026, 1, 1), null, DebtState.ACTIVE, null, null, null, DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, DebtInterestPeriod.MONTHLY, null),
                "DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED");
    }

    @Test
    void restoreRejectsNonManualInterestOnlyDebts() {
        assertCode(() -> Debt.restore(1L, 1L, 10L, 5L, DebtSourceType.INSTALLMENT_EXPENSE, "D", null, cop("1000"), cop("1200"), cop("1000"), 12, cop("100"),
                LocalDate.of(2026, 1, 1), null, DebtState.ACTIVE, null, null, null, DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, DebtInterestPeriod.MONTHLY, null),
                "DEBT_SOURCE_INVALID");
    }

    @Test
    void scheduledDebtsKeepTheirBehaviourAndRejectAnInterestRateOrPeriod() {
        Debt scheduled = Debt.createManual(1L, 10L, "Libranza", null, cop("1000"), 10, cop("120"), LocalDate.of(2026, 1, 1), null, null);
        assertThat(scheduled.repaymentMode()).isEqualTo(DebtRepaymentMode.STANDARD);
        assertThat(scheduled.periodicInterestRate()).isNull();
        assertThat(scheduled.interestPeriod()).isNull();
        assertThat(scheduled.originatedOn()).isNull();
        assertThat(scheduled.expectedInterest()).isNull();
        assertThat(scheduled.isInterestOnly()).isFalse();
        assertCode(() -> Debt.createManual(1L, 10L, "D", null, cop("1000"), null, null, LocalDate.of(2026, 1, 1), null, null, null, ONE_PERCENT, null, null), "DEBT_INTEREST_RATE_INVALID");
        assertCode(() -> Debt.createManual(1L, 10L, "D", null, cop("1000"), null, null, LocalDate.of(2026, 1, 1), null, null, null, null, DebtInterestPeriod.MONTHLY, null), "DEBT_INTEREST_RATE_INVALID");
        assertCode(() -> scheduled.increaseCapital(cop("10")), "DEBT_NOT_INTEREST_ONLY");
        assertCode(() -> scheduled.decreaseCapital(cop("10")), "DEBT_NOT_INTEREST_ONLY");
    }

    @ParameterizedTest
    @CsvSource({"50000000,500000.00", "45000000,450000.00", "40000000,400000.00", "30000000,300000.00", "0,0.00", "33333.33,333.33", "1234.55,12.35"})
    void expectedInterestIsBalanceTimesRateHalfUp(String balance, String expected) {
        assertThat(DebtInterestCalculator.expectedInterest(new BigDecimal(balance), ONE_PERCENT)).isEqualTo(new BigDecimal(expected));
    }

    @Test
    void expectedInterestOfTheDebtUsesTheCurrentBalance() {
        Debt debt = interestOnly("50000000", ONE_PERCENT);
        assertThat(debt.expectedInterest()).isEqualTo(new BigDecimal("500000.00"));
        Debt afterCapital = debt.applyPayment(cop("10000000"));
        assertThat(afterCapital.expectedInterest()).isEqualTo(new BigDecimal("400000.00"));
        assertThat(afterCapital.applyPayment(cop("40000000")).expectedInterest()).isEqualTo(new BigDecimal("0.00"));
    }

    @Test
    void nominalAndEffectiveAnnualRatesForOnePercentMonthly() {
        assertThat(DebtInterestCalculator.nominalAnnualRate(ONE_PERCENT)).isEqualTo(new BigDecimal("0.120000"));
        assertThat(DebtInterestCalculator.effectiveAnnualRate(ONE_PERCENT)).isEqualTo(new BigDecimal("0.126825"));
        assertThat(DebtInterestCalculator.effectiveAnnualRate(new BigDecimal("0.020000"))).isEqualTo(new BigDecimal("0.268242"));
        assertThat(DebtInterestCalculator.nominalAnnualRate(new BigDecimal("0.015"))).isEqualTo(new BigDecimal("0.180000"));
    }

    @Test
    void interestOnlyPaymentsNeverChangeTheBalanceButCapitalDoes() {
        Debt debt = interestOnly("50000000", ONE_PERCENT);
        assertThat(debt.applyPayment(Money.zeroCop()).remainingBalance()).isEqualTo(cop("50000000"));
        Debt settled = debt.applyPayment(cop("50000000"));
        assertThat(settled.state()).isEqualTo(DebtState.PAID);
        assertCode(() -> settled.applyPayment(Money.zeroCop()), "DEBT_ALREADY_PAID");
        assertCode(() -> debt.applyPayment(cop("50000001")), "DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE");
    }

    @Test
    void additionalDisbursementIncreasesTotalScheduledTotalAndRemainingTogether() {
        Debt debt = interestOnly("30000000", ONE_PERCENT).increaseCapital(cop("20000000"));
        assertThat(debt.totalAmount()).isEqualTo(cop("50000000"));
        assertThat(debt.scheduledTotalAmount()).isEqualTo(cop("50000000"));
        assertThat(debt.remainingBalance()).isEqualTo(cop("50000000"));
        assertThat(debt.expectedInterest()).isEqualTo(new BigDecimal("500000.00"));
    }

    @Test
    void additionalDisbursementKeepsAmortizedCapitalWhenThereAreAlreadyCapitalPayments() {
        Debt debt = interestOnly("30000000", ONE_PERCENT).applyPayment(cop("10000000")).increaseCapital(cop("20000000"));
        assertThat(debt.totalAmount()).isEqualTo(cop("50000000"));
        assertThat(debt.remainingBalance()).isEqualTo(cop("40000000")); // 50M total - 10M amortized
    }

    @Test
    void increasingCapitalIsRejectedOnPaidAndCancelledDebtsAndWithNonPositiveAmounts() {
        Debt paid = interestOnly("1000", ONE_PERCENT).applyPayment(cop("1000"));
        assertCode(() -> paid.increaseCapital(cop("10")), "CAPITAL_MOVEMENT_DEBT_PAID");
        Debt cancelled = interestOnly("1000", ONE_PERCENT).cancel();
        assertCode(() -> cancelled.increaseCapital(cop("10")), "CAPITAL_MOVEMENT_DEBT_CANCELLED");
        assertCode(() -> interestOnly("1000", ONE_PERCENT).increaseCapital(Money.zeroCop()), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
        assertCode(() -> interestOnly("1000", ONE_PERCENT).increaseCapital(null), "CAPITAL_MOVEMENT_AMOUNT_INVALID");
    }

    @Test
    void decreasingCapitalIsAllowedOnlyWhileThePendingCapitalCoversIt() {
        Debt debt = interestOnly("30000000", ONE_PERCENT).increaseCapital(cop("20000000"));
        Debt cancelledDisbursement = debt.decreaseCapital(cop("20000000"));
        assertThat(cancelledDisbursement.totalAmount()).isEqualTo(cop("30000000"));
        assertThat(cancelledDisbursement.remainingBalance()).isEqualTo(cop("30000000"));
        assertThat(cancelledDisbursement.state()).isEqualTo(DebtState.ACTIVE);

        Debt amortized = debt.applyPayment(cop("35000000")); // pending 15M < 20M
        assertCode(() -> amortized.decreaseCapital(cop("20000000")), "CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE");
        Debt boundary = debt.applyPayment(cop("30000000")); // pending 20M == 20M
        Debt reduced = boundary.decreaseCapital(cop("20000000"));
        assertThat(reduced.totalAmount()).isEqualTo(cop("30000000"));
        assertThat(reduced.remainingBalance()).isEqualTo(Money.zeroCop());
        assertThat(reduced.state()).isEqualTo(DebtState.PAID); // everything left was already amortized
    }

    @Test
    void decreasingCapitalIsRejectedOnPaidCancelledAndScheduledDebts() {
        Debt paid = interestOnly("1000", ONE_PERCENT).applyPayment(cop("1000"));
        assertCode(() -> paid.decreaseCapital(cop("10")), "DEBT_NOT_ACTIVE");
        assertCode(() -> interestOnly("1000", ONE_PERCENT).cancel().decreaseCapital(cop("10")), "DEBT_ALREADY_CANCELLED");
    }

    @Test
    void revertingACapitalPaymentIsStillLimitedByTheTotalThatAlreadyIncludesDisbursements() {
        Debt debt = interestOnly("30000000", ONE_PERCENT).increaseCapital(cop("20000000")).applyPayment(cop("10000000"));
        assertThat(debt.revertPayment(cop("10000000")).remainingBalance()).isEqualTo(cop("50000000"));
        assertCode(() -> debt.revertPayment(cop("10000001")), "DEBT_PAYMENT_REVERT_EXCEEDS_TOTAL");
    }

    @Test
    void createManualRemainsCompatibleWithTheOriginalConstructors() {
        Debt debt = Debt.createManual(1L, 10L, "Libranza", null, cop("1000"), null, null, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), null, cop("600"));
        assertThat(debt.repaymentMode()).isEqualTo(DebtRepaymentMode.STANDARD);
        assertThat(debt.remainingBalance()).isEqualTo(cop("600"));
        assertThat(debt.endDate()).isEqualTo(LocalDate.of(2027, 1, 1));
    }
}
