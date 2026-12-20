package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.in.GetCashflowPort;
import com.easyfinance.analytics.application.port.in.GetCashflowSummaryPort;
import com.easyfinance.analytics.application.port.in.GetIncomesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowQuery;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.CategoryAggregationLevel;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.port.in.AssignIncomePeriodPort;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.ListIncomesPort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Dashboard cash-flow summary by the EFFECTIVE income period (ciclo 15/12-14/01 = Enero 2027), with the real figures of the report that motivated it.
 * Expenses and debt payments stay by their own date; income follows the basis (ASSIGNED by default, RECEIVED = previous behaviour).
 */
class CashflowSummaryAssignedIncomeIT extends InterestOnlyITSupport {

    @Autowired CreateIncomePort createIncomePort;
    @Autowired AssignIncomePeriodPort assignPort;
    @Autowired CancelIncomePort cancelIncomePort;
    @Autowired ListIncomesPort listIncomesPort;
    @Autowired GetCashflowSummaryPort cashflowSummaryPort;
    @Autowired GetCashflowPort cashflowPort;
    @Autowired GetMonthlySummaryPort monthlySummaryPort;
    @Autowired GetIncomesByCategoryPort incomesByCategoryPort;

    private static final LocalDate FROM = LocalDate.of(2026, 12, 15), TO = LocalDate.of(2027, 1, 14);

    @AfterEach
    void clearKey() {
        RequestIdempotencyContext.clear();
    }

    private record World(Fx fx, long i1, long i2, long i3, long i4) {
    }

    /** The four incomes of the real case (all automatic: reception month + 1 = January 2027), the paid expense and the debt payment. */
    private World world() {
        Fx fx = fixture();
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,?,?,?)", fx.accountId(), 15, 2020, 1);
        jdbc.update("DELETE FROM incomes WHERE account_id = ?", fx.accountId());
        jdbc.update("DELETE FROM expenses WHERE account_id = ?", fx.accountId());
        long i1 = income(fx, "10466380", LocalDate.of(2026, 12, 2)).id();
        long i2 = income(fx, "7866841", LocalDate.of(2026, 12, 9)).id();
        long i3 = income(fx, "2382379", LocalDate.of(2026, 12, 14)).id();
        long i4 = income(fx, "5952100", LocalDate.of(2026, 12, 15)).id();
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), fx.catHouse(), fx.pmDebit(), fx.partA(), "Gasto pagado", 684702, "COP", LocalDate.of(2026, 12, 20), "PAID", "ACTIVE", "SIMPLE", "MANUAL");
        var debt = createScheduled(fx, "5000000", 10, "1699354");
        pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "1699354", "0", LocalDate.of(2027, 1, 5));
        return new World(fx, i1, i2, i3, i4);
    }

    private IncomeResponse income(Fx fx, String amount, LocalDate date) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), null, fx.catIncome(), "Ingreso real", cop(amount), date, null, null));
    }

    private void assign(Fx fx, long id, FinancialPeriodChoice choice) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), id, choice));
    }

    private com.easyfinance.analytics.application.response.CashflowSummaryResponse summary(Fx fx, LocalDate from, LocalDate to, IncomeBasis basis) {
        currentUser.set(fx.partA());
        return cashflowSummaryPort.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), from, to, null, null, null, basis));
    }

    @Test
    void theRealCycleShowsTheAssignedIncomeNotJustWhatWasReceivedInTheRange() {
        World w = world();
        var s = summary(w.fx(), FROM, TO, null); // default = ASSIGNED
        assertThat(s.incomeBasis()).isEqualTo("ASSIGNED");
        assertThat(s.totalIncome()).isEqualByComparingTo("26667700");
        assertThat(s.totalSimpleExpenseOutflow()).isEqualByComparingTo("684702");
        assertThat(s.totalDebtPaymentOutflow()).isEqualByComparingTo("1699354");
        assertThat(s.totalOutflow()).isEqualByComparingTo("2384056");
        assertThat(s.netCashflow()).isEqualByComparingTo("24283644");
        assertThat(s.receivedIncome()).isEqualByComparingTo("5952100");
        assertThat(s.assignedIncome()).isEqualByComparingTo("26667700");
        assertThat(s.netReceivedCashflow()).isEqualByComparingTo("3568044");
        assertThat(s.incomeBridge().assigned()).isEqualByComparingTo("26667700");
        assertThat(s.incomeBridge().received()).isEqualByComparingTo("5952100");

        // RECEIVED keeps the previous behaviour exactly
        var r = summary(w.fx(), FROM, TO, IncomeBasis.RECEIVED);
        assertThat(r.incomeBasis()).isEqualTo("RECEIVED");
        assertThat(r.totalIncome()).isEqualByComparingTo("5952100");
        assertThat(r.netCashflow()).isEqualByComparingTo("3568044");
        assertThat(r.totalOutflow()).isEqualByComparingTo("2384056");
        assertThat(r.assignedIncome()).isEqualByComparingTo("26667700");
        assertThat(r.netReceivedCashflow()).isEqualByComparingTo("3568044");
    }

    @Test
    void movingCancellingAndPartialRangesFollowTheEffectivePeriod() {
        World w = world();
        // a manual assignment moves the income out of January and into February (the next cycle) in the cash-flow summary
        assign(w.fx(), w.i4(), FinancialPeriodChoice.explicit(2027, 2));
        assertThat(summary(w.fx(), FROM, TO, null).totalIncome()).isEqualByComparingTo("20715600");
        assertThat(summary(w.fx(), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 14), null).totalIncome()).isEqualByComparingTo("5952100");
        assertThat(summary(w.fx(), FROM, TO, IncomeBasis.RECEIVED).totalIncome()).as("cash keeps the received date").isEqualByComparingTo("5952100");
        assign(w.fx(), w.i4(), FinancialPeriodChoice.AUTO);
        assertThat(summary(w.fx(), FROM, TO, null).totalIncome()).isEqualByComparingTo("26667700");
        assertThat(summary(w.fx(), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 14), null).totalIncome()).isEqualByComparingTo("0");

        // cancelled incomes never add up
        currentUser.set(w.fx().partA());
        cancelIncomePort.cancelIncome(w.fx().accountId(), w.i3());
        assertThat(summary(w.fx(), FROM, TO, null).totalIncome()).isEqualByComparingTo("24285321");

        // partial range: the window of January starts on 15/12; a range from 20/12 holds no window start
        assertThat(summary(w.fx(), LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), null).totalIncome()).isEqualByComparingTo("0");
        assertThat(summary(w.fx(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 16), null).totalIncome()).isEqualByComparingTo("24285321");
        // year change: December receptions are January of the next year, not December
        assertThat(summary(w.fx(), LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 14), null).totalIncome()).isEqualByComparingTo("0");
    }

    @Test
    void everyConsumerGivesTheSameAssignedFigureForTheSamePeriod() {
        World w = world();
        assign(w.fx(), w.i1(), FinancialPeriodChoice.explicit(2027, 2)); // shifted out
        BigDecimal expected = new BigDecimal("16201320"); // 7866841 + 2382379 + 5952100
        Fx fx = w.fx();
        currentUser.set(fx.partA());
        assertThat(summary(fx, FROM, TO, null).assignedIncome()).isEqualByComparingTo(expected);
        assertThat(summary(fx, FROM, TO, null).totalIncome()).isEqualByComparingTo(expected);
        assertThat(monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2027, 1, PeriodType.FINANCIAL_CYCLE, null)).assignedIncome()).isEqualByComparingTo(expected);
        var cat = incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(fx.accountId(), FROM, TO, null, null, IncomeStatus.ACTIVE, CategoryAggregationLevel.LEAF, IncomeBasis.ASSIGNED));
        assertThat(cat.items().stream().map(i -> i.amount()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(expected);
        assertThat(cat.incomeBridge().assigned()).isEqualByComparingTo(expected);
        BigDecimal listed = listIncomesPort.listIncomes(new ListIncomesQuery(fx.accountId(), 2027, 1, null, null, null, null, null, null, PageQuery.of(0, 50), null,
                PeriodType.FINANCIAL_CYCLE, null, IncomeBasis.ASSIGNED, null, null)).content().stream().map(IncomeResponse::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(listed).isEqualByComparingTo(expected);
    }

    @Test
    void cycleSeriesFollowsTheEffectivePeriodByDefaultAndMonthStaysByReceivedDate() {
        World w = world();
        Fx fx = w.fx();
        currentUser.set(fx.partA());
        var assigned = cashflowPort.getCashflow(new CashflowQuery(fx.accountId(), LocalDate.of(2026, 11, 15), LocalDate.of(2027, 2, 14), CashflowGroupBy.CYCLE, null, null, null));
        assertThat(assigned.incomeBasis()).isEqualTo("ASSIGNED");
        var jan = assigned.items().stream().filter(i -> i.period().equals("2027-01")).findFirst().orElseThrow();
        assertThat(jan.totalIncome()).isEqualByComparingTo("26667700");
        assertThat(jan.totalOutflow()).isEqualByComparingTo("2384056");
        assertThat(jan.netCashflow()).isEqualByComparingTo("24283644");
        var received = cashflowPort.getCashflow(new CashflowQuery(fx.accountId(), LocalDate.of(2026, 11, 15), LocalDate.of(2027, 2, 14), CashflowGroupBy.CYCLE, null, null, null, IncomeBasis.RECEIVED));
        assertThat(received.incomeBasis()).isEqualTo("RECEIVED");
        assertThat(received.items().stream().filter(i -> i.period().equals("2027-01")).findFirst().orElseThrow().totalIncome()).isEqualByComparingTo("5952100");
        // calendar cuts are real cash by received date (documented)
        var month = cashflowPort.getCashflow(new CashflowQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), CashflowGroupBy.MONTH, null));
        assertThat(month.incomeBasis()).isEqualTo("RECEIVED");
        assertThat(month.items().getFirst().totalIncome()).isEqualByComparingTo("26667700");
    }
}
