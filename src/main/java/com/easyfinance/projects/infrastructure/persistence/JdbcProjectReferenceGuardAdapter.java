package com.easyfinance.projects.infrastructure.persistence;

import com.easyfinance.shared.application.ProjectReferenceGuardPort;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

@Component
public class JdbcProjectReferenceGuardAdapter implements ProjectReferenceGuardPort {
    private final JdbcTemplate jdbc;
    public JdbcProjectReferenceGuardAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEconomicCost) {
        BigDecimal allocated = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'", BigDecimal.class, accountId, expenseId);
        if (allocated != null && allocated.compareTo(newEconomicCost) > 0) throw blocked();
    }

    @Override
    public void requireExpenseUnchanged(Long accountId, Long expenseId, BigDecimal newAmount, LocalDate newDate, Long newPaymentMethodId) {
        var current = jdbc.query("SELECT amount,expense_date,payment_method_id FROM expenses WHERE account_id=? AND id=?", (rs,n) -> new Object[]{rs.getBigDecimal(1),rs.getObject(2,LocalDate.class),rs.getLong(3)}, accountId, expenseId);
        if (current.isEmpty()) return;
        BigDecimal allocated = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE'", BigDecimal.class, accountId, expenseId);
        if (allocated == null || allocated.signum() == 0) return;
        Object[] row=current.get(0);
        if ((newAmount != null && newAmount.compareTo((BigDecimal)row[0]) != 0) || (newDate != null && !newDate.equals(row[1])) || (newPaymentMethodId != null && !newPaymentMethodId.equals(((Number)row[2]).longValue()))) throw blocked();
    }

    @Override
    public void requireExpenseNotReconciled(Long accountId, Long expenseId) {
        Boolean referenced = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM project_expense_allocations WHERE account_id=? AND expense_id=? AND status='ACTIVE')", Boolean.class, accountId, expenseId);
        if (Boolean.TRUE.equals(referenced)) throw blocked();
    }

    private ConflictException blocked() { return new ConflictException(RECORD_REFERENCED_CODE, "The expense is referenced by an active project allocation; cancel or replace the allocation first."); }
}
