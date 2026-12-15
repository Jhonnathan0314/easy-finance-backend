package com.easyfinance.periods.infrastructure;

import com.easyfinance.periods.application.port.out.UniformCycleRepositoryPort;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.periods.domain.UniformCyclePlanner;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactRow;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class JdbcUniformCycleRepository implements UniformCycleRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcUniformCycleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void setLockTimeout(String timeout) {
        if (!timeout.matches("\\d+(ms|s)")) {
            throw new IllegalArgumentException("Invalid lock timeout.");
        }
        jdbc.execute("SET LOCAL lock_timeout = '" + timeout + "'");
    }

    @Override
    public void lockForUniform(Long accountId) {
        try {
            jdbc.query("SELECT id FROM accounts WHERE id = ? FOR NO KEY UPDATE", rs -> {
            }, accountId);
            jdbc.query("SELECT id FROM budgets WHERE account_id = ? ORDER BY id FOR UPDATE", rs -> {
            }, accountId);
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('budgets_period:' || ?::text, 0))", rs -> {
            }, accountId);
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public List<BudgetRow> budgets(Long accountId) {
        return jdbc.query("SELECT id, year, month, status, period_type, period_start, period_end FROM budgets WHERE account_id = ? ORDER BY year, month",
                (rs, n) -> new BudgetRow(rs.getLong("id"), rs.getInt("year"), rs.getInt("month"), rs.getString("status"), rs.getString("period_type"),
                        rs.getDate("period_start").toLocalDate(), rs.getDate("period_end").toLocalDate()), accountId);
    }

    @Override
    public List<ImpactRow> impacts(Long accountId) {
        return jdbc.query("""
                        SELECT i.id, i.debt_id, i.budget_id, i.sub_budget_id, i.period_year, i.period_month, i.status, i.expected_amount, i.paid_amount, d.start_date, d.installment_count
                        FROM budget_impacts i JOIN debts d ON d.account_id = i.account_id AND d.id = i.debt_id
                        WHERE i.account_id = ? ORDER BY i.debt_id, i.period_year, i.period_month
                        """,
                (rs, n) -> new ImpactRow(rs.getLong("id"), rs.getLong("debt_id"), rs.getLong("budget_id"), rs.getLong("sub_budget_id"), rs.getInt("period_year"),
                        rs.getInt("period_month"), rs.getString("status"), rs.getBigDecimal("expected_amount"), rs.getBigDecimal("paid_amount"),
                        rs.getDate("start_date").toLocalDate(), (Integer) rs.getObject("installment_count")), accountId);
    }

    @Override
    public Map<Long, Long> derivedSubBudgetBudget(Long accountId) {
        Map<Long, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT i.id AS impact_id, s.budget_id FROM budget_impacts i JOIN sub_budgets s ON s.account_id = i.account_id AND s.id = i.sub_budget_id WHERE i.account_id = ?",
                rs -> {
                    out.put(rs.getLong("impact_id"), rs.getLong("budget_id"));
                }, accountId);
        return out;
    }

    @Override
    public void updateBudgetWindow(Long accountId, Long budgetId, PeriodType type, LocalDate start, LocalDate end, Long updatedBy) {
        try {
            int rows = jdbc.update("UPDATE budgets SET period_type = ?, period_start = ?, period_end = ?, updated_at = NOW(), updated_by = ? WHERE account_id = ? AND id = ?",
                    type.name(), Date.valueOf(start), Date.valueOf(end), updatedBy, accountId, budgetId);
            if (rows != 1) {
                throw new ConflictException("PERIOD_PREVIEW_STALE", "Budget " + budgetId + " no longer exists in the account.");
            }
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public Long createBudget(Long accountId, ResolvedPeriod period, Long createdBy) {
        String name = "Budget " + period.label().getYear() + "-" + String.format("%02d", period.label().getMonthValue());
        try {
            return jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end, created_by, updated_by) "
                            + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?) RETURNING id", Long.class,
                    accountId, period.label().getYear(), period.label().getMonthValue(), name, period.type().name(), Date.valueOf(period.start()), Date.valueOf(period.end()),
                    createdBy, createdBy);
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public Map<YearMonth, Long> budgetIdsByLabel(Long accountId) {
        Map<YearMonth, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT id, year, month FROM budgets WHERE account_id = ?", rs -> {
            out.put(YearMonth.of(rs.getInt("year"), rs.getInt("month")), rs.getLong("id"));
        }, accountId);
        return out;
    }

    @Override
    public void moveImpact(Long accountId, Long impactId, Long subBudgetId, Long targetBudgetId, YearMonth label) {
        try {
            int impact = jdbc.update("UPDATE budget_impacts SET budget_id = ?, period_year = ?, period_month = ?, updated_at = NOW() WHERE account_id = ? AND id = ?",
                    targetBudgetId, label.getYear(), label.getMonthValue(), accountId, impactId);
            int sub = jdbc.update("UPDATE sub_budgets SET budget_id = ?, updated_at = NOW() WHERE account_id = ? AND id = ?", targetBudgetId, accountId, subBudgetId);
            if (impact != 1 || sub != 1) {
                throw new ConflictException("PERIOD_PREVIEW_STALE", "Impact " + impactId + " changed concurrently.");
            }
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public Long replaceValidities(Long accountId, int day, Long createdBy) {
        jdbc.update("DELETE FROM account_period_configs WHERE account_id = ?", accountId);
        return jdbc.queryForObject("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month, created_by) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, accountId, day, UniformCyclePlanner.RETROACTIVE_FROM.getYear(), UniformCyclePlanner.RETROACTIVE_FROM.getMonthValue(), createdBy);
    }

    @Override
    public Map<String, String> originFingerprint(Long accountId) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("expenses", hash("SELECT id, expense_date, amount, status FROM expenses WHERE account_id = ?", accountId));
        out.put("incomes", hash("SELECT id, income_date, amount, status, assigned_period_year, assigned_period_month FROM incomes WHERE account_id = ?", accountId));
        out.put("manualPlans", hash("SELECT id, budget_id, planned_amount, status FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL'", accountId));
        out.put("impactAmounts", hash("SELECT id, debt_id, expected_amount, paid_amount, status FROM budget_impacts WHERE account_id = ?", accountId));
        out.put("debtPayments", hash("SELECT id, debt_id, amount, payment_date, status FROM debt_payments WHERE account_id = ?", accountId));
        return out;
    }

    private String hash(String sql, Long accountId) {
        // md5 over the ordered text of every row: any difference in any column changes it (md5 is a change detector here, not a security primitive)
        String wrapped = "SELECT COALESCE(md5(string_agg(t::text, '|' ORDER BY t.id)), 'empty') FROM (" + sql + ") t";
        return jdbc.queryForObject(wrapped, String.class, accountId);
    }

    @Override
    public long explicitIncomeAssignments(Long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ? AND status = 'ACTIVE' AND assigned_period_year IS NOT NULL", Long.class, accountId);
    }

    private static final String CYCLE_OCCURRENCES = """
            FROM recurrence_occurrences o JOIN recurrence_rules r ON r.account_id = o.account_id AND r.id = o.rule_id
            WHERE o.account_id = ? AND r.frequency = 'CYCLE' AND o.state IN ('PLANNED', 'DUE') AND o.linked_record_id IS NULL AND o.scheduled_on >= ?""";
    /** Budget-threshold alerts are keyed BUDGET:{subBudgetId}:{start}:{end}; one is stale when no current sub-budget/budget pair produces that key. */
    private static final String STALE_BUDGET_ALERTS = """
            FROM financial_alerts a WHERE a.account_id = ? AND a.dedup_key LIKE 'BUDGET:%' AND NOT EXISTS (
                SELECT 1 FROM sub_budgets sb JOIN budgets b ON b.account_id = sb.account_id AND b.id = sb.budget_id
                WHERE sb.account_id = a.account_id AND a.dedup_key = 'BUDGET:' || sb.id || ':' || b.period_start || ':' || b.period_end)""";

    @Override
    public CycleDependentData cycleDependentData(Long accountId, LocalDate today, java.util.Collection<Long> budgetsChangingWindow) {
        long occurrences = jdbc.queryForObject("SELECT COUNT(*) " + CYCLE_OCCURRENCES, Long.class, accountId, Date.valueOf(today));
        // stale NOW, or keyed by the current window of a budget whose window is about to change (stale as soon as the operation rewrites it)
        long alerts = jdbc.queryForObject("SELECT COUNT(*) " + STALE_BUDGET_ALERTS + " OR (a.account_id = ? AND a.dedup_key LIKE 'BUDGET:%' AND EXISTS (SELECT 1 FROM sub_budgets sb JOIN budgets b ON b.account_id = sb.account_id AND b.id = sb.budget_id "
                + "WHERE sb.account_id = a.account_id AND b.id = ANY (?) AND a.dedup_key = 'BUDGET:' || sb.id || ':' || b.period_start || ':' || b.period_end))", Long.class,
                accountId, accountId, budgetsChangingWindow.toArray(new Long[0]));
        return new CycleDependentData(occurrences, alerts);
    }

    @Override
    public CycleDependentData regenerateCycleDependentData(Long accountId, LocalDate today) {
        // alerts of the occurrences first (source_id has no FK); recipients cascade
        jdbc.update("DELETE FROM financial_alerts a WHERE a.account_id = ? AND a.source_type = 'RECURRENCE' AND a.source_id IN (SELECT o.id " + CYCLE_OCCURRENCES + ")", accountId, accountId, Date.valueOf(today));
        long occurrences = jdbc.update("DELETE FROM recurrence_occurrences WHERE id IN (SELECT o.id " + CYCLE_OCCURRENCES + ")", accountId, Date.valueOf(today));
        long alerts = jdbc.update("DELETE FROM financial_alerts WHERE id IN (SELECT a.id " + STALE_BUDGET_ALERTS + ")", accountId);
        return new CycleDependentData(occurrences, alerts);
    }

    @Override
    public BigDecimal activeExpensesTotal(Long accountId, LocalDate from, LocalDate to) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM expenses WHERE account_id = ? AND status = 'ACTIVE' AND expense_date BETWEEN ? AND ?",
                BigDecimal.class, accountId, Date.valueOf(from), Date.valueOf(to));
    }

    /** The overlap trigger (23P01), unique violations of a stale plan, deadlocks and lock timeouts are retryable conflicts, never a 500. */
    private static RuntimeException translate(DataAccessException ex) {
        String state = sqlState(ex);
        if (state != null) {
            if (state.equals("23P01") || String.valueOf(ex.getMessage()).contains("ex_budgets_account_period_no_overlap")) {
                return new ConflictException("BUDGET_PERIOD_OVERLAP", "The budget period overlaps another budget of the account.", ex);
            }
            if (state.equals("23505") || state.equals("40P01") || state.equals("40001") || state.equals("55P03")) {
                return new ConflictException("PERIOD_PREVIEW_STALE", "The account is being modified concurrently; request a fresh preview.", ex);
            }
        }
        return ex;
    }

    private static String sqlState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
