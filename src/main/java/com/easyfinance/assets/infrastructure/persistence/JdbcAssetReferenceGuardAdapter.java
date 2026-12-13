package com.easyfinance.assets.infrastructure.persistence;

import com.easyfinance.shared.application.AssetReferenceGuardPort;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

/** JDBC implementation of the record-side asset guard (see the port for the lock order). Does nothing when nothing references the record. */
@Component
public class JdbcAssetReferenceGuardAdapter implements AssetReferenceGuardPort {

    private final JdbcTemplate jdbc;

    public JdbcAssetReferenceGuardAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private boolean expenseReferenced(Long accountId, Long expenseId) {
        jdbc.query("SELECT id FROM expenses WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
        }, accountId, expenseId);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM asset_capitalizations WHERE account_id = ? AND expense_id = ? AND status = 'ACTIVE')", Boolean.class, accountId, expenseId));
    }

    private boolean incomeReferenced(Long accountId, Long incomeId) {
        jdbc.query("SELECT id FROM incomes WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
        }, accountId, incomeId);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM asset_disposal_incomes di JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id "
                + "WHERE di.account_id = ? AND di.income_id = ? AND d.status = 'ACTIVE')", Boolean.class, accountId, incomeId));
    }

    private static ConflictException referenced(String what) {
        return new ConflictException(RECORD_REFERENCED_CODE, "The " + what + " is referenced by an active asset capitalization / disposal; cancel it first.");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseNotReferenced(Long accountId, Long expenseId) {
        if (expenseReferenced(accountId, expenseId)) {
            throw referenced("expense");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseUnchanged(Long accountId, Long expenseId, BigDecimal newAmount, LocalDate newDate, Long newPaymentMethodId) {
        if (!expenseReferenced(accountId, expenseId)) {
            return;
        }
        boolean changed = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM expenses e WHERE e.account_id = ? AND e.id = ? AND ((CAST(? AS numeric) IS NOT NULL AND e.amount <> CAST(? AS numeric)) "
                + "OR (CAST(? AS date) IS NOT NULL AND e.expense_date <> CAST(? AS date)) OR (CAST(? AS bigint) IS NOT NULL AND e.payment_method_id <> CAST(? AS bigint))))", Boolean.class,
                accountId, expenseId, newAmount, newAmount, newDate == null ? null : java.sql.Date.valueOf(newDate), newDate == null ? null : java.sql.Date.valueOf(newDate), newPaymentMethodId, newPaymentMethodId));
        if (changed) {
            throw referenced("expense");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireIncomeNotReferenced(Long accountId, Long incomeId) {
        if (incomeReferenced(accountId, incomeId)) {
            throw referenced("income");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireIncomeUnchanged(Long accountId, Long incomeId, BigDecimal newAmount, LocalDate newDate) {
        if (!incomeReferenced(accountId, incomeId)) {
            return;
        }
        boolean changed = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM incomes i WHERE i.account_id = ? AND i.id = ? AND ((CAST(? AS numeric) IS NOT NULL AND i.amount <> CAST(? AS numeric)) "
                + "OR (CAST(? AS date) IS NOT NULL AND i.income_date <> CAST(? AS date))))", Boolean.class,
                accountId, incomeId, newAmount, newAmount, newDate == null ? null : java.sql.Date.valueOf(newDate), newDate == null ? null : java.sql.Date.valueOf(newDate)));
        if (changed) {
            throw referenced("income");
        }
    }

    @Override
    public BigDecimal capitalizedOnExpense(Long accountId, Long expenseId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM asset_capitalizations WHERE account_id = ? AND expense_id = ? AND status = 'ACTIVE' AND treatment IN ('ACQUISITION', 'IMPROVEMENT')",
                BigDecimal.class, accountId, expenseId);
    }

    @Override
    public BigDecimal disposedOnIncome(Long accountId, Long incomeId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(di.amount), 0) FROM asset_disposal_incomes di JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id "
                + "WHERE di.account_id = ? AND di.income_id = ? AND d.status = 'ACTIVE'", BigDecimal.class, accountId, incomeId);
    }
}
