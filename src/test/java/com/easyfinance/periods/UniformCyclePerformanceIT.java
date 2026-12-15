package com.easyfinance.periods;

import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CICLOS-01 F2 performance criteria (§8.2): applyUniform with 10,000 synthetic impacts under the account lock in <= 5 s (linear in budgets + impacts; it never walks expenses or incomes),
 * the preview's range queries on a large account use the (account_id, date) index and never a sequential scan of expenses.
 */
class UniformCyclePerformanceIT extends PeriodsITSupport {

    @Autowired UniformCyclePort uniform;

    @AfterEach
    void clear() {
        RequestIdempotencyContext.clear();
    }

    @Test
    void applyWithTenThousandImpactsAndAHundredThousandExpensesStaysWithinTheBudget() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long a = fx.accountId();
        long category = category(a, "EXPENSE");
        long pm = paymentMethod(a);
        // 180 calendar budgets 2020-01 .. 2034-12
        jdbc.update("""
                INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end)
                SELECT ?, extract(year FROM m)::int, extract(month FROM m)::int, 'B', 'ACTIVE', 'CALENDAR_MONTH', m::date, (m + INTERVAL '1 month' - INTERVAL '1 day')::date
                FROM generate_series(DATE '2020-01-01', DATE '2034-12-01', INTERVAL '1 month') m
                """, a);
        // 200 debts of 50 installments each = 10,000 impacts, each with its derived plan, placed the way the calendar model places them
        jdbc.update("""
                INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, installment_count, installment_amount, installment_currency, start_date, state)
                SELECT ?, ?, 'MANUAL', 'Perf ' || g, 5000000, 5000000, 5000000, 50, 100000, 'COP', DATE '2020-01-20' + (g * 11) * INTERVAL '1 day', 'ACTIVE' FROM generate_series(1, 200) g
                """, a, fx.admin());
        jdbc.update("""
                INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type, debt_id)
                SELECT ?, b.id, ?, 'Debt ' || d.id, 100000, 'ACTIVE', 'DEBT_DERIVED', d.id
                FROM debts d JOIN LATERAL generate_series(0, 49) n ON true
                JOIN budgets b ON b.account_id = d.account_id AND b.period_start <= (d.start_date + n * INTERVAL '1 month')::date AND b.period_end >= (d.start_date + n * INTERVAL '1 month')::date
                WHERE d.account_id = ?
                """, a, category, a);
        jdbc.update("""
                INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, paid_amount, status)
                SELECT s.account_id, s.budget_id, s.id, s.debt_id, b.year, b.month, 100000, 0, 'ACTIVE' FROM sub_budgets s JOIN budgets b ON b.id = s.budget_id WHERE s.account_id = ? AND s.source_type = 'DEBT_DERIVED'
                """, a);
        // 120,000 expenses and 8,000 incomes over six years, 5 % of the incomes explicitly assigned
        jdbc.update("""
                INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type)
                SELECT ?, ?, ?, ?, 'E', 1000 + (g % 500), 'COP', DATE '2020-01-01' + (g % 2500), 'PAID', 'ACTIVE', 'SIMPLE' FROM generate_series(1, 120000) g
                """, a, category, pm, fx.admin());
        long incomeCategory = category(a, "INCOME");
        jdbc.update("""
                INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status, assigned_period_year, assigned_period_month)
                SELECT ?, ?, ?, 'I', 1000000, 'COP', DATE '2020-01-01' + (g % 2500), 'ACTIVE', CASE WHEN g % 20 = 0 THEN 2024 END, CASE WHEN g % 20 = 0 THEN 6 END FROM generate_series(1, 8000) g
                """, a, incomeCategory, fx.admin());
        jdbc.execute("ANALYZE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ?", Integer.class, a)).isEqualTo(10_000);

        currentUser.as(fx.admin());
        long t0 = System.nanoTime();
        var preview = uniform.preview(a, 15);
        long previewMs = (System.nanoTime() - t0) / 1_000_000;
        assertThat(preview.blockers()).isEmpty();
        assertThat(preview.impactMoves()).hasSizeGreaterThan(5_000);

        RequestIdempotencyContext.set("key-perf-1-" + a);
        long t1 = System.nanoTime();
        uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()));
        long applyMs = (System.nanoTime() - t1) / 1_000_000;
        RequestIdempotencyContext.clear();

        var back = uniform.preview(a, 1);
        RequestIdempotencyContext.set("key-perf-2-" + a);
        long t2 = System.nanoTime();
        uniform.apply(new ApplyUniformCycle(a, 1, back.previewHash()));
        long backMs = (System.nanoTime() - t2) / 1_000_000;

        System.out.printf("PERF F2: preview(15)=%d ms, apply(15)=%d ms (%d budgets, %d impacts moved), apply(1)=%d ms%n", previewMs, applyMs, preview.budgetChanges().size(), preview.impactMoves().size(), backMs);
        assertThat(applyMs).as("apply with 10,000 impacts").isLessThanOrEqualTo(5_000);
        assertThat(backMs).as("reverting the day").isLessThanOrEqualTo(5_000);
        assertThat(previewMs).as("preview").isLessThanOrEqualTo(5_000);

        // the range query of the preview/execution reads uses the index, never a sequential scan of expenses
        String plan = String.join("\n", jdbc.queryForList("EXPLAIN SELECT COALESCE(SUM(amount), 0) FROM expenses WHERE account_id = " + a + " AND status = 'ACTIVE' AND expense_date BETWEEN DATE '2024-05-15' AND DATE '2024-06-14'", String.class));
        System.out.println(plan);
        assertThat(plan).doesNotContain("Seq Scan on expenses");
        assertThat(plan).contains("Index");
    }
}
