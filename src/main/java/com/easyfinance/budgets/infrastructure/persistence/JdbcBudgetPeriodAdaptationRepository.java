package com.easyfinance.budgets.infrastructure.persistence;

import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Plain JDBC on purpose: the adaptation writes only the period columns of a budget (a JPA save would rewrite every column, e.g. a concurrently renamed budget). */
@Repository
public class JdbcBudgetPeriodAdaptationRepository implements BudgetPeriodAdaptationRepositoryPort {

    private static final String OVERLAP_GUARD = "ex_budgets_account_period_no_overlap";

    private final JdbcTemplate jdbc;

    public JdbcBudgetPeriodAdaptationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lockAccount(Long accountId) {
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
    public List<Budget> findBudgets(Long accountId) {
        return jdbc.query("SELECT id, account_id, year, month, name, status, period_type, period_start, period_end, created_at, updated_at FROM budgets "
                        + "WHERE account_id = ? ORDER BY year, month",
                (rs, n) -> Budget.restore(rs.getLong("id"), rs.getLong("account_id"), rs.getInt("year"), rs.getInt("month"), rs.getString("name"),
                        BudgetStatus.valueOf(rs.getString("status")), PeriodType.valueOf(rs.getString("period_type")),
                        rs.getDate("period_start").toLocalDate(), rs.getDate("period_end").toLocalDate(),
                        rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), accountId);
    }

    @Override
    public void updatePeriod(Long accountId, Long budgetId, PeriodType type, java.time.LocalDate start, java.time.LocalDate end, Long updatedBy) {
        try {
            int rows = jdbc.update("UPDATE budgets SET period_type = ?, period_start = ?, period_end = ?, updated_at = NOW(), updated_by = ? WHERE account_id = ? AND id = ?",
                    type.name(), Date.valueOf(start), Date.valueOf(end), updatedBy, accountId, budgetId);
            if (rows != 1) {
                throw new ConflictException("BUDGET_ADAPTATION_PLAN_STALE", "Budget " + budgetId + " no longer exists in the account.");
            }
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public Optional<AppliedAdaptation> findApplied(Long accountId, String planHash) {
        return jdbc.query("SELECT id, account_id, plan_hash, applied_at, items_count, summary_json::text AS summary FROM budget_period_adaptations WHERE account_id = ? AND plan_hash = ?",
                (rs, n) -> new AppliedAdaptation(rs.getLong("id"), rs.getLong("account_id"), rs.getString("plan_hash"), rs.getTimestamp("applied_at").toInstant(),
                        rs.getInt("items_count"), rs.getString("summary")), accountId, planHash).stream().findFirst();
    }

    @Override
    public AppliedAdaptation insertApplied(Long accountId, String planHash, Long appliedBy, int itemsCount, String summaryJson) {
        return jdbc.queryForObject("INSERT INTO budget_period_adaptations (account_id, plan_hash, applied_by, items_count, summary_json) VALUES (?, ?, ?, ?, CAST(? AS jsonb)) "
                        + "RETURNING id, account_id, plan_hash, applied_at, items_count, summary_json::text AS summary",
                (rs, n) -> new AppliedAdaptation(rs.getLong("id"), rs.getLong("account_id"), rs.getString("plan_hash"), rs.getTimestamp("applied_at").toInstant(),
                        rs.getInt("items_count"), rs.getString("summary")), accountId, planHash, appliedBy, itemsCount, summaryJson);
    }

    @Override
    public BudgetStats stats(Long accountId, Long budgetId) {
        Map<String, Object> sub = jdbc.queryForMap("SELECT COUNT(*) AS n, COALESCE(SUM(planned_amount), 0) AS total FROM sub_budgets WHERE account_id = ? AND budget_id = ? AND status = 'ACTIVE'", accountId, budgetId);
        Map<String, Integer> impacts = new LinkedHashMap<>();
        impacts.put("ACTIVE", 0);
        impacts.put("PAID", 0);
        impacts.put("CANCELLED", 0);
        jdbc.query("SELECT status, COUNT(*) AS n FROM budget_impacts WHERE account_id = ? AND budget_id = ? GROUP BY status", rs -> {
            impacts.put(rs.getString("status"), rs.getInt("n"));
        }, accountId, budgetId);
        return new BudgetStats(((Number) sub.get("n")).intValue(), (BigDecimal) sub.get("total"), impacts);
    }

    @Override
    public List<OutOfRangePayment> paidImpactDatesOutsideTarget(Long accountId, Long budgetId, java.time.LocalDate currentStart, java.time.LocalDate currentEnd,
                                                                java.time.LocalDate targetStart, java.time.LocalDate targetEnd) {
        Date cs = Date.valueOf(currentStart);
        Date ce = Date.valueOf(currentEnd);
        Date ts = Date.valueOf(targetStart);
        Date te = Date.valueOf(targetEnd);
        return jdbc.query("""
                        SELECT DISTINCT p.debt_id, p.id AS payment_id, p.payment_date AS dt
                        FROM budget_impacts i
                        JOIN debt_payments p ON p.account_id = i.account_id AND p.debt_id = i.debt_id AND p.status = 'ACTIVE'
                        WHERE i.account_id = ? AND i.budget_id = ? AND i.status = 'PAID'
                          AND p.payment_date BETWEEN ? AND ? AND p.payment_date NOT BETWEEN ? AND ?
                        UNION
                        SELECT DISTINCT p.debt_id, p.id AS payment_id, e.expense_date AS dt
                        FROM budget_impacts i
                        JOIN debt_payments p ON p.account_id = i.account_id AND p.debt_id = i.debt_id AND p.status = 'ACTIVE'
                        JOIN expenses e ON e.account_id = p.account_id AND e.source_debt_payment_id = p.id AND e.status = 'ACTIVE'
                        WHERE i.account_id = ? AND i.budget_id = ? AND i.status = 'PAID'
                          AND e.expense_date BETWEEN ? AND ? AND e.expense_date NOT BETWEEN ? AND ?
                        ORDER BY 3, 1, 2
                        """,
                (rs, n) -> new OutOfRangePayment(rs.getLong("debt_id"), rs.getLong("payment_id"), rs.getDate("dt").toLocalDate()),
                accountId, budgetId, cs, ce, ts, te, accountId, budgetId, cs, ce, ts, te);
    }

    @Override
    public CountSum activeExpenses(Long accountId, java.time.LocalDate from, java.time.LocalDate to) {
        return jdbc.queryForObject("SELECT COUNT(*) AS n, COALESCE(SUM(amount), 0) AS total FROM expenses WHERE account_id = ? AND status = 'ACTIVE' AND expense_date BETWEEN ? AND ?",
                (rs, n) -> new CountSum(rs.getLong("n"), rs.getBigDecimal("total")), accountId, Date.valueOf(from), Date.valueOf(to));
    }

    /** The overlap trigger (23P01) and deadlocks / lock timeouts are conflicts the caller can retry, never a 500. */
    private static RuntimeException translate(DataAccessException ex) {
        String state = sqlState(ex);
        if (state != null) {
            if (state.equals("23P01") || String.valueOf(ex.getMessage()).contains(OVERLAP_GUARD)) {
                return new ConflictException("BUDGET_PERIOD_OVERLAP", "The budget period overlaps another budget of the account.", ex);
            }
            if (state.equals("40P01") || state.equals("40001") || state.equals("55P03")) {
                return new ConflictException("BUDGET_ADAPTATION_PLAN_STALE", "The account budgets are being modified concurrently; retry with a fresh plan.", ex);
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
