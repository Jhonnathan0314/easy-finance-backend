package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.DebtAnalyticsQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsState;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the documented behaviour: debt balances and counts in analytics are CURRENT (point-in-time at generation), not the balance at
 * the close of the queried period. A past month queried after the balance changed returns TODAY's balance; only the payments made
 * inside the period are period-based.
 */
class DebtBalancePointInTimeIT extends InterestOnlyITSupport {

    private static final LocalDate MARCH = LocalDate.of(2026, 3, 10);
    private static final LocalDate MAY = LocalDate.of(2026, 5, 10);

    @Test
    void monthlySummaryOfAPastMonthReturnsTheCurrentBalanceAndCurrentStateCounts() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "10000000");
        pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "100000", MARCH);   // March: only interest paid; balance still 10M

        var march = analytics.getMonthlySummary(fx.accountId(), 2026, 3, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));
        assertThat(march.totalDebtRemaining()).isEqualByComparingTo("10000000");
        assertThat(march.totalDebtPaidInMonth()).isEqualByComparingTo("100000");
        assertThat(march.activeDebtsCount()).isEqualTo(1);
        assertThat(march.paidDebtsCount()).isZero();

        // After March closed, 4M of capital is amortized (May): the balance of the debt changes.
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "4000000", "0", MAY);
        var marchAgain = analytics.getMonthlySummary(fx.accountId(), 2026, 3, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));
        assertThat(marchAgain.totalDebtRemaining()).as("CURRENT balance, not the 10M it was at the close of March").isEqualByComparingTo("6000000");
        assertThat(marchAgain.totalDebtPaidInMonth()).as("period-based figure is unchanged").isEqualByComparingTo("100000");

        // Even a month with no activity at all (before the debt existed) reports today's balance.
        var january = analytics.getMonthlySummary(fx.accountId(), 2026, 1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));
        assertThat(january.totalDebtRemaining()).isEqualByComparingTo("6000000");
        assertThat(january.activeDebtsCount()).isEqualTo(1);

        // Settling the debt later moves it from "active" to "paid" for EVERY queried month (current state).
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "6000000", "0", MAY.plusDays(1));
        var marchPaid = analytics.getMonthlySummary(fx.accountId(), 2026, 3, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31));
        assertThat(marchPaid.totalDebtRemaining()).isEqualByComparingTo("0");
        assertThat(marchPaid.activeDebtsCount()).isZero();
        assertThat(marchPaid.paidDebtsCount()).isEqualTo(1);
        assertThat(marchPaid.totalDebtPaidInMonth()).isEqualByComparingTo("100000");
    }

    @Test
    void debtSummaryAndDebtAnalyticsAlsoReportTheCurrentBalanceWhateverTheRange() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "10000000");
        pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "100000", MARCH);
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "4000000", "0", MAY);

        assertThat(analytics.getDebtSummary(fx.accountId()).totalRemainingBalance()).isEqualByComparingTo("6000000");

        var onlyMarch = analytics.getDebtAnalytics(new DebtAnalyticsQuery(fx.accountId(), LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31),
                CashflowGroupBy.MONTH, DebtAnalyticsState.ALL, null, null, null));
        assertThat(onlyMarch.summary().interestPaid()).isEqualByComparingTo("100000");     // period-based
        assertThat(onlyMarch.summary().capitalPaid()).isEqualByComparingTo("0");            // the May payment is outside the range
        assertThat(onlyMarch.summary().remainingAmount()).as("current balance, not the balance at 2026-03-31").isEqualByComparingTo("6000000");
        assertThat(onlyMarch.debts()).singleElement().satisfies(d -> assertThat(d.remainingAmount()).isEqualByComparingTo("6000000"));
        assertThat(onlyMarch.generatedAt()).isNotNull();
    }
}
