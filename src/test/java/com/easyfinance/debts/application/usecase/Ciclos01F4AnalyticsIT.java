package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.in.GetCashflowSummaryPort;
import com.easyfinance.analytics.application.port.in.GetIncomesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.CategoryAggregationLevel;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.analytics.application.response.CategoryAmountItem;
import com.easyfinance.analytics.application.response.CategoryBreakdownResponse;
import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.port.in.AssignIncomePeriodPort;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CICLOS-01 F4: income analytics by assigned financial period (ASSIGNED, default) vs received date (RECEIVED), with the bridge between both.
 * Against a real PostgreSQL. Synthetic data only. Invariants: each income counts exactly once at its effective date; real cash never
 * follows the assignment; the bridge is computed from the same incomes as the figures it explains.
 */
class Ciclos01F4AnalyticsIT extends InterestOnlyITSupport {

    @Autowired CreateIncomePort createIncomePort;
    @Autowired AssignIncomePeriodPort assignPort;
    @Autowired CancelIncomePort cancelIncomePort;
    @Autowired GetIncomesByCategoryPort incomesByCategoryPort;
    @Autowired GetCashflowSummaryPort cashflowSummaryPort;
    @Autowired GetMonthlySummaryPort monthlySummaryPort;

    @AfterEach
    void clearKey() {
        RequestIdempotencyContext.clear();
    }

    private long incomeCategory(Fx fx, String name) {
        return jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), name + System.nanoTime(), (name + System.nanoTime()).toLowerCase(), "INCOME", "ACTIVE");
    }

    private IncomeResponse income(Fx fx, long category, String amount, LocalDate date) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), null, category, "Ingreso sintético", cop(amount), date, null, null));
    }

    private void assign(Fx fx, long incomeId, int year, int month) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), incomeId, FinancialPeriodChoice.explicit(year, month)));
    }

    private void uniformDay(Fx fx, int day) {
        jdbc.update("DELETE FROM account_period_configs WHERE account_id = ?", fx.accountId());
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,?,?,?)", fx.accountId(), day, 2000, 1);
    }

    private CategoryBreakdownResponse byCategory(Fx fx, LocalDate from, LocalDate to, Long category, IncomeStatus status, IncomeBasis basis) {
        currentUser.set(fx.partA());
        return incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(fx.accountId(), from, to, category, null, status, CategoryAggregationLevel.LEAF, basis));
    }

    private static BigDecimal sum(CategoryBreakdownResponse response) {
        return response.items().stream().map(CategoryAmountItem::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Fixture with cycle 15 uniform: A received 12-10 assigned to 2027-01; B received 12-20 automatic; C received 2027-01-05 assigned to 2026-11. */
    private record Scenario(Fx fx, long cat, IncomeResponse a, IncomeResponse b, IncomeResponse c) {
    }

    private Scenario scenario() {
        Fx fx = fixture();
        uniformDay(fx, 15);
        long cat = incomeCategory(fx, "Sueldo");
        IncomeResponse a = income(fx, cat, "1000000.10", LocalDate.of(2026, 12, 10));
        IncomeResponse b = income(fx, cat, "2000000.20", LocalDate.of(2026, 12, 20));
        IncomeResponse c = income(fx, cat, "500000.30", LocalDate.of(2027, 1, 5));
        assign(fx, a.id(), 2027, 1);
        assign(fx, c.id(), 2026, 11);
        return new Scenario(fx, cat, a, b, c);
    }

    // ---------------------------------------------------------------------------------------------------- default and labels

    @Test
    void defaultBasisIsAssignedAndInternalCallersKeepTheReceivedMeaning() {
        Scenario s = scenario();
        LocalDate from = LocalDate.of(2026, 12, 15), to = LocalDate.of(2027, 1, 14);

        currentUser.set(s.fx().partA());
        var byDefault = incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(s.fx().accountId(), from, to, s.cat(), null, null, CategoryAggregationLevel.LEAF, null));
        assertThat(byDefault.incomeBasis()).isEqualTo("ASSIGNED");

        // the six-argument constructor (financial report, historic callers) is by received date, exactly as before F4
        var legacy = incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(s.fx().accountId(), from, to, s.cat(), null, null));
        assertThat(legacy.incomeBasis()).isEqualTo("RECEIVED");
        assertThat(sum(legacy)).isEqualByComparingTo("2500000.50");
    }

    // ---------------------------------------------------------------------------------------------------- ASSIGNED vs RECEIVED

    @Test
    void assignedCountsEachIncomeOnceAtItsPeriodWindowAndReceivedAtItsDate() {
        Scenario s = scenario();
        LocalDate from = LocalDate.of(2026, 12, 15), to = LocalDate.of(2027, 1, 14); // window of the label 2027-01 with day 15

        var assigned = byCategory(s.fx(), from, to, s.cat(), null, IncomeBasis.ASSIGNED);
        // A (assigned to 2027-01) and B (automatic, 12-20) are in the window; C was received 01-05 but belongs to 2026-11
        assertThat(sum(assigned)).isEqualByComparingTo("3000000.30");
        assertThat(assigned.incomeBridge().assigned()).isEqualByComparingTo("3000000.30");

        var received = byCategory(s.fx(), from, to, s.cat(), null, IncomeBasis.RECEIVED);
        assertThat(sum(received)).isEqualByComparingTo("2500000.50"); // B and C by received date
        assertThat(received.incomeBridge().received()).isEqualByComparingTo("2500000.50");

        // the bridge is the same in both responses and explains the gap
        assertThat(assigned.incomeBridge()).isEqualTo(received.incomeBridge());
        assertThat(assigned.incomeBridge().difference()).isEqualByComparingTo("499999.80");
        assertThat(assigned.incomeBridge().assigned().subtract(assigned.incomeBridge().received())).isEqualByComparingTo(assigned.incomeBridge().difference());

        // the budget view of the same period (monthly-summary) says the same number: the endpoints agree
        currentUser.set(s.fx().partA());
        var monthly = monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(s.fx().accountId(), 2027, 1, PeriodType.FINANCIAL_CYCLE, null, IncomeBasis.ASSIGNED));
        assertThat(monthly.assignedIncome()).isEqualByComparingTo(assigned.incomeBridge().assigned());
        assertThat(monthly.incomeBridge().received()).isEqualByComparingTo("2500000.50");
        assertThat(monthly.incomeBridge().difference()).isEqualByComparingTo("499999.80");
    }

    @Test
    void anIncomeCountsInExactlyOnePeriodAcrossAPartitionOfWindows() {
        Scenario s = scenario();
        // consecutive windows (day 15) covering every income of the scenario; the fixture income of 2026-05-02 is outside them
        LocalDate[][] windows = {
                {LocalDate.of(2026, 10, 15), LocalDate.of(2026, 11, 14)},
                {LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 14)},
                {LocalDate.of(2026, 12, 15), LocalDate.of(2027, 1, 14)},
                {LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 14)}
        };
        BigDecimal assignedTotal = BigDecimal.ZERO, receivedTotal = BigDecimal.ZERO;
        for (LocalDate[] w : windows) {
            assignedTotal = assignedTotal.add(sum(byCategory(s.fx(), w[0], w[1], s.cat(), null, IncomeBasis.ASSIGNED)));
            receivedTotal = receivedTotal.add(sum(byCategory(s.fx(), w[0], w[1], s.cat(), null, IncomeBasis.RECEIVED)));
        }
        assertThat(assignedTotal).as("Σ assigned = Σ received over a complete partition").isEqualByComparingTo(receivedTotal).isEqualByComparingTo("3500000.60");

        // C (received 2027-01-05) is in the 2026-11 window only: not duplicated in the window of its received date
        assertThat(sum(byCategory(s.fx(), windows[0][0], windows[0][1], s.cat(), null, IncomeBasis.ASSIGNED))).isEqualByComparingTo("500000.30");
        assertThat(sum(byCategory(s.fx(), windows[3][0], windows[3][1], s.cat(), null, IncomeBasis.ASSIGNED))).isEqualByComparingTo("0");

        // and over the whole range both bases are the same total, so the bridge has no difference
        var whole = byCategory(s.fx(), LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), null, null, IncomeBasis.ASSIGNED);
        assertThat(whole.incomeBridge().difference()).isEqualByComparingTo("0");
    }

    @Test
    void withoutAssignmentsTheAssignedBasisIsTheReceptionMonthPlusOneAndTotalsMatchOverTheWholeRange() {
        Fx fx = fixture();
        uniformDay(fx, 15);
        long cat = incomeCategory(fx, "Extra");
        income(fx, cat, "100.10", LocalDate.of(2026, 12, 14));   // automatic: Jan 2027
        income(fx, cat, "200.20", LocalDate.of(2026, 12, 15));   // automatic: Jan 2027
        income(fx, cat, "300.30", LocalDate.of(2027, 1, 31));    // automatic: Feb 2027
        record Case(LocalDate from, LocalDate to, String expected) {}
        for (Case c : new Case[]{
                new Case(LocalDate.of(2026, 11, 15), LocalDate.of(2026, 12, 14), "0"),        // Dec label: nothing received in November
                new Case(LocalDate.of(2026, 12, 15), LocalDate.of(2027, 1, 14), "300.30"),    // Jan label: the two December incomes
                new Case(LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 14), "300.30")}) {  // Feb label: the January income
            var assigned = byCategory(fx, c.from(), c.to(), null, null, IncomeBasis.ASSIGNED);
            assertThat(sum(assigned)).as(c.from() + ".." + c.to()).isEqualByComparingTo(c.expected());
            assertThat(assigned.incomeBridge().assigned()).isEqualByComparingTo(c.expected());
        }
        var whole = byCategory(fx, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), null, null, IncomeBasis.ASSIGNED);
        assertThat(whole.incomeBridge().difference()).isEqualByComparingTo("0");
        assertThat(sum(whole)).isEqualByComparingTo(sum(byCategory(fx, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), null, null, IncomeBasis.RECEIVED)));
    }

    // ---------------------------------------------------------------------------------------------------- filters, status, isolation

    @Test
    void filtersAndStatusApplyToBothBasesAndToTheBridge() {
        Scenario s = scenario();
        long other = incomeCategory(s.fx(), "Otros");
        IncomeResponse d = income(s.fx(), other, "70.70", LocalDate.of(2026, 12, 25));
        IncomeResponse e = income(s.fx(), other, "80.80", LocalDate.of(2026, 12, 26));
        assign(s.fx(), e.id(), 2027, 1);
        currentUser.set(s.fx().partA());
        RequestIdempotencyContext.set(uniqueKey());
        cancelIncomePort.cancelIncome(s.fx().accountId(), d.id());

        LocalDate from = LocalDate.of(2026, 12, 15), to = LocalDate.of(2027, 1, 14);
        var onlyOther = byCategory(s.fx(), from, to, other, null, IncomeBasis.ASSIGNED);
        assertThat(sum(onlyOther)).as("category filter, cancelled excluded by default").isEqualByComparingTo("80.80");
        assertThat(onlyOther.incomeBridge().assigned()).isEqualByComparingTo("80.80");
        assertThat(onlyOther.incomeBridge().received()).isEqualByComparingTo("80.80");

        var cancelled = byCategory(s.fx(), from, to, other, IncomeStatus.CANCELLED, IncomeBasis.ASSIGNED);
        assertThat(sum(cancelled)).isEqualByComparingTo("70.70");
        assertThat(byCategory(s.fx(), from, to, other, IncomeStatus.CANCELLED, IncomeBasis.RECEIVED).incomeBridge().received()).isEqualByComparingTo("70.70");
    }

    @Test
    void otherAccountsNeverLeakIntoTheFigures() {
        Scenario s = scenario();
        // an income of another account assigned to the same label must not appear
        long otherCat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                s.fx().otherAccountId(), "OtraCat" + System.nanoTime(), "otracat" + System.nanoTime(), "INCOME", "ACTIVE");
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status, assigned_period_year, assigned_period_month) VALUES (?,?,?,?,?,?,?,?,?,?)",
                s.fx().otherAccountId(), otherCat, s.fx().otherPart(), "Ajeno", 999_999_999, "COP", LocalDate.of(2026, 12, 20), "ACTIVE", 2027, 1);

        var mine = byCategory(s.fx(), LocalDate.of(2026, 12, 15), LocalDate.of(2027, 1, 14), null, null, IncomeBasis.ASSIGNED);
        assertThat(sum(mine)).isEqualByComparingTo("3000000.30");
        assertThat(mine.incomeBridge().assigned()).isEqualByComparingTo("3000000.30");

        currentUser.set(s.fx().otherPart());
        var theirs = incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(s.fx().otherAccountId(), LocalDate.of(2026, 12, 15), LocalDate.of(2027, 1, 14), null, null, null, CategoryAggregationLevel.LEAF, IncomeBasis.ASSIGNED));
        assertThat(sum(theirs)).isEqualByComparingTo("999999999");
        assertThat(theirs.incomeBridge().assigned()).isEqualByComparingTo("999999999");
    }

    // ---------------------------------------------------------------------------------------------------- real cash stays real

    @Test
    void cashflowSummaryStaysByReceivedDateAndOnlyInformsTheBridge() {
        Scenario s = scenario();
        LocalDate from = LocalDate.of(2026, 12, 15), to = LocalDate.of(2027, 1, 14);
        currentUser.set(s.fx().partA());
        var cash = cashflowSummaryPort.getCashflowSummary(new CashflowSummaryQuery(s.fx().accountId(), from, to, null, null, null, IncomeBasis.RECEIVED));

        assertThat(cash.totalIncome()).as("real cash is by received date: B and C").isEqualByComparingTo("2500000.50");
        assertThat(cash.incomeBridge().received()).isEqualByComparingTo(cash.totalIncome());
        assertThat(cash.incomeBridge().assigned()).isEqualByComparingTo("3000000.30");
        assertThat(cash.incomeBridge().difference()).isEqualByComparingTo("499999.80");
        // the net cash flow does not move with the assignment
        BigDecimal netBefore = cash.netCashflow();
        assign(s.fx(), s.b().id(), 2026, 9);
        currentUser.set(s.fx().partA());
        var after = cashflowSummaryPort.getCashflowSummary(new CashflowSummaryQuery(s.fx().accountId(), from, to, null, null, null, IncomeBasis.RECEIVED));
        assertThat(after.totalIncome()).isEqualByComparingTo(cash.totalIncome());
        assertThat(after.netCashflow()).isEqualByComparingTo(netBefore);
        assertThat(after.incomeBridge().assigned()).isEqualByComparingTo("1000000.10"); // B left the window
    }

    @Test
    void monthlySummaryExposesTheBridgeOfItsOwnFigures() {
        Scenario s = scenario();
        currentUser.set(s.fx().partA());
        var summary = monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(s.fx().accountId(), 2027, 1, PeriodType.FINANCIAL_CYCLE, null, null));
        assertThat(summary.incomeBasis()).isEqualTo("ASSIGNED");
        assertThat(summary.incomeBridge().assigned()).isEqualByComparingTo(summary.assignedIncome());
        assertThat(summary.incomeBridge().received()).isEqualByComparingTo(summary.receivedIncome());
        assertThat(summary.incomeBridge().difference()).isEqualByComparingTo(summary.assignedIncome().subtract(summary.receivedIncome()));
        assertThat(summary.totalIncome()).isEqualByComparingTo(summary.assignedIncome());
    }

    // ---------------------------------------------------------------------------------------------------- the day changes, the assignment does not

    @Test
    void changingTheCycleDayReinterpretsWindowsButKeepsEachAssignmentAndTheTotals() {
        Scenario s = scenario();
        BigDecimal before = byCategory(s.fx(), LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), null, null, IncomeBasis.ASSIGNED).incomeBridge().assigned();

        uniformDay(s.fx(), 1); // calendar months: label 2027-01 is now 2027-01-01..2027-01-31
        var january = byCategory(s.fx(), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31), s.cat(), null, IncomeBasis.ASSIGNED);
        assertThat(sum(january)).as("A is assigned to 2027-01 and B (received 12-20, automatic = reception month + 1) is 2027-01: both start their window on 2027-01-01; C is assigned to 2026-11").isEqualByComparingTo("3000000.30");
        var december = byCategory(s.fx(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), s.cat(), null, IncomeBasis.ASSIGNED);
        assertThat(sum(december)).as("nothing received in November and nothing assigned to December").isEqualByComparingTo("0");

        BigDecimal after = byCategory(s.fx(), LocalDate.of(2026, 1, 1), LocalDate.of(2027, 12, 31), null, null, IncomeBasis.ASSIGNED).incomeBridge().assigned();
        assertThat(after).isEqualByComparingTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ? AND assigned_period_year IS NOT NULL", Long.class, s.fx().accountId())).isEqualTo(2L);
    }
}
