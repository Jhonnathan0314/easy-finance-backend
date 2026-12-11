package com.easyfinance.periods;

import com.easyfinance.analytics.application.port.in.GetBudgetSummaryPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.budgets.application.command.UpsertBudgetCommand;
import com.easyfinance.budgets.application.port.in.BudgetCycleAdaptationPort;
import com.easyfinance.budgets.application.port.in.UpsertBudgetPort;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.periods.application.command.PeriodCommands.ListPeriods;
import com.easyfinance.periods.application.command.PeriodCommands.ResolvePeriod;
import com.easyfinance.periods.application.command.PeriodCommands.SetPeriodConfig;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodQueryPort;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Immutability: configuring, replacing, reverting or being refused a cycle validity (clock fixed 2026-12-10) changes NOTHING in business tables,
 * closed periods keep their ranges and budget-summary amounts are identical before and after.
 */
class PeriodsImmutabilityIT extends PeriodsITSupport {

    private static final List<String> TABLES = List.of("budgets", "sub_budgets", "budget_impacts", "expenses", "incomes", "debts", "debt_payments", "categories", "payment_methods");

    @Autowired PeriodConfigPort config;
    @Autowired PeriodQueryPort periods;
    @Autowired UpsertBudgetPort upsert;
    @Autowired BudgetCycleAdaptationPort proposal;
    @Autowired GetBudgetSummaryPort budgetSummary;
    @Autowired GetMonthlySummaryPort monthly;
    @Autowired CreateInstallmentExpensePort installments;

    private Map<String, String> fingerprint(long account) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String table : TABLES) {
            Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS n, md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) AS h FROM " + table + " t WHERE t.account_id = ?", account);
            out.put(table, row.get("n") + ":" + row.get("h"));
        }
        return out;
    }

    private void seed(Fx fx) {
        long exp = category(fx.accountId(), "EXPENSE");
        long inc = category(fx.accountId(), "INCOME");
        long pm = paymentMethod(fx.accountId());
        long card = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), "Card" + System.nanoTime(), "card" + System.nanoTime(), "CREDIT_CARD", "ACTIVE");
        currentUser.as(fx.admin());
        for (int[] ym : new int[][]{{2026, 10}, {2026, 11}, {2026, 12}, {2027, 1}, {2027, 2}, {2027, 3}}) {
            long budget = upsert.upsertBudget(new UpsertBudgetCommand(fx.accountId(), ym[0], ym[1], "B", BudgetStatus.ACTIVE)).id();
            for (int k = 0; k < 3; k++) {
                jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        fx.accountId(), budget, exp, "Sub" + k, 1000 * (k + 1), "COP", 50 * k, "COP", "ACTIVE", "MANUAL");
            }
        }
        for (String d : List.of("2026-10-31", "2026-11-01", "2026-11-30", "2026-12-01", "2026-12-14", "2026-12-15", "2026-12-31", "2027-01-14", "2027-01-15")) {
            income(fx.accountId(), inc, fx.admin(), 1000, d);
            expense(fx.accountId(), exp, pm, fx.admin(), 300, d);
        }
        installments.createInstallmentExpense(new CreateInstallmentExpenseCommand(fx.accountId(), null, exp, card, "Laptop", Money.cop(new BigDecimal("250000")),
                LocalDate.parse("2026-12-01"), 3, Money.cop(new BigDecimal("100000")), LocalDate.parse("2026-12-20"), "Debt", null));
        long debt = jdbc.queryForObject("SELECT id FROM debts WHERE account_id = ? ORDER BY id LIMIT 1", Long.class, fx.accountId());
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), debt, fx.admin(), "INSTALLMENT", 100000, 100000, 0, "COP", LocalDate.parse("2026-11-20"), "ACTIVE");
        currentUser.as(null);
    }

    private List<String> closedPeriods(Fx fx) {
        List<String> out = new ArrayList<>();
        for (int year : new int[]{2026}) {
            for (int month = 1; month <= 11; month++) {
                var p = periods.resolve(new ResolvePeriod(fx.accountId(), year, month, null, null, null));
                out.add(p.year() + "-" + p.month() + " " + p.start() + ".." + p.end() + " " + p.periodType() + " " + p.transition());
            }
        }
        periods.list(new ListPeriods(fx.accountId(), 12, null, null, 2026, 11)).forEach(p -> out.add("L" + p.year() + "-" + p.month() + " " + p.start() + ".." + p.end() + " " + p.periodType()));
        return out;
    }

    private static String stable(Object response) {
        return response.toString().replaceAll("generatedAt=[^,\\]]+", "generatedAt=*");
    }

    private List<String> amounts(Fx fx) {
        List<String> out = new ArrayList<>();
        for (int[] ym : new int[][]{{2026, 10}, {2026, 11}, {2026, 12}, {2027, 1}, {2027, 2}, {2027, 3}}) {
            var s = budgetSummary.getBudgetSummary(new MonthlyAnalyticsQuery(fx.accountId(), ym[0], ym[1]));
            out.add(ym[0] + "-" + ym[1] + " " + stable(s));
        }
        // the cycle-typed parameters never alter an existing budget
        for (int[] ym : new int[][]{{2026, 12}, {2027, 1}}) {
            out.add("cycle " + ym[1] + " " + stable(budgetSummary.getBudgetSummary(new MonthlyAnalyticsQuery(fx.accountId(), ym[0], ym[1], PeriodType.FINANCIAL_CYCLE, null))).replaceAll("periodType=[A-Z_]+", ""));
        }
        return out;
    }

    @Test
    void configuringCyclesNeverChangesBusinessDataClosedPeriodsOrBudgetAmounts() {
        Fx fx = fixture();
        seed(fx);
        currentUser.as(fx.admin());
        Map<String, String> data0 = fingerprint(fx.accountId());
        List<String> closed0 = closedPeriods(fx);
        List<String> amounts0 = amounts(fx);
        long txDates0 = jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND expense_date BETWEEN '2026-10-01' AND '2027-01-31'", Long.class, fx.accountId());
        List<String> dates0 = jdbc.queryForList("SELECT expense_date::text FROM expenses WHERE account_id = ? ORDER BY id", String.class, fx.accountId());
        assertThat(data0.get("budgets")).startsWith("6:");
        assertThat(data0.get("budget_impacts")).doesNotStartWith("0:");
        assertThat(data0.get("debt_payments")).startsWith("1:");
        assertThat(data0.get("sub_budgets")).startsWith("21:");

        Runnable[] steps = {
                () -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1)),            // create
                () -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1)),            // idempotent
                () -> config.set(new SetPeriodConfig(fx.accountId(), 20, 2027, 2)),            // replace the pending one
                () -> config.set(new SetPeriodConfig(fx.accountId(), 1, 2027, 2)),             // back to calendar
                () -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1)),            // set again
                () -> expectCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2026, 12)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST"),
                () -> expectCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 15, 2026, 6)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST"),
                () -> expectCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 12, 2026, 11)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST"),
                () -> expectCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 30, 2027, 3)), "PERIOD_CONFIG_INVALID_DAY"),
                () -> expectCode(() -> config.set(new SetPeriodConfig(fx.accountId(), 10, 2027, 1)), "PERIOD_CONFIG_EFFECTIVE_IN_PAST"), // would open 2026-12-10 = today
                () -> proposal.propose(fx.accountId(), 15, 2027, 1),                            // read-only proposal
                () -> proposal.propose(fx.accountId(), 20, 2027, 2),
        };
        for (int i = 0; i < steps.length; i++) {
            steps[i].run();
            assertThat(fingerprint(fx.accountId())).as("business tables after step " + i).isEqualTo(data0);
            assertThat(closedPeriods(fx)).as("closed periods after step " + i).isEqualTo(closed0);
            assertThat(amounts(fx)).as("budget-summary after step " + i).isEqualTo(amounts0);
        }
        assertThat(jdbc.queryForList("SELECT expense_date::text FROM expenses WHERE account_id = ? ORDER BY id", String.class, fx.accountId())).isEqualTo(dates0);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND expense_date BETWEEN '2026-10-01' AND '2027-01-31'", Long.class, fx.accountId())).isEqualTo(txDates0);
        // the only persisted effect is the validity itself
        assertThat(jdbc.queryForList("SELECT cycle_start_day, effective_year, effective_month FROM account_period_configs WHERE account_id = ?", fx.accountId())).singleElement()
                .satisfies(row -> assertThat(row.get("cycle_start_day")).isEqualTo(15));
        // every closed label (<= 2026-11) is still its calendar month; the target scenario applies from the labels after
        assertThat(periods.resolve(new ResolvePeriod(fx.accountId(), 2026, 11, null, null, null)).start()).isEqualTo(LocalDate.parse("2026-11-01"));
        assertThat(periods.resolve(new ResolvePeriod(fx.accountId(), 2027, 1, null, null, null)).start()).isEqualTo(LocalDate.parse("2026-12-15"));
        // existing budgets keep their calendar snapshot (including the ones whose label would become a cycle)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND period_type = 'CALENDAR_MONTH' AND period_start = make_date(year, month, 1)", Integer.class, fx.accountId())).isEqualTo(6);
    }

    @Test
    void monthlySummaryOfClosedMonthsIsIdenticalBeforeAndAfterConfiguring() {
        Fx fx = fixture();
        seed(fx);
        currentUser.as(fx.admin());
        List<String> before = new ArrayList<>();
        for (int m = 10; m <= 12; m++) {
            before.add(stable(monthly.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2026, m))));
        }
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        List<String> after = new ArrayList<>();
        for (int m = 10; m <= 12; m++) {
            after.add(stable(monthly.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), 2026, m))));
        }
        assertThat(after).isEqualTo(before);
    }

    @Test
    void configuringOneAccountNeverTouchesTheDataOfAnother() {
        Fx fx = fixture();
        seed(fx);
        Map<String, String> other0 = fingerprint(fx.otherAccountId());
        currentUser.as(fx.admin());
        config.set(new SetPeriodConfig(fx.accountId(), 15, 2027, 1));
        assertThat(fingerprint(fx.otherAccountId())).isEqualTo(other0);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.otherAccountId())).isZero();
    }

    private static void expectCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
}
