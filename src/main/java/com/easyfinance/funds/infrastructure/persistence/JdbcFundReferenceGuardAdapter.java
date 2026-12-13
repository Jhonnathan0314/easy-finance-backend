package com.easyfinance.funds.infrastructure.persistence;

import com.easyfinance.shared.application.FundReferenceGuardPort;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.infrastructure.cashreference.CashReferenceMath;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/** JDBC implementation of the record-side fund guard (see the port for the lock order). Does nothing when nothing references the record. */
@Component
public class JdbcFundReferenceGuardAdapter implements FundReferenceGuardPort {

    private final JdbcTemplate jdbc;

    public JdbcFundReferenceGuardAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private BigDecimal utilized(Long accountId, Long expenseId) {
        // lock the expense row first (the writer normally holds it already) so the read below starts after any committed utilization
        jdbc.query("SELECT id FROM expenses WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
        }, accountId, expenseId);
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM fund_movements WHERE account_id = ? AND expense_id = ? AND movement_type = 'UTILIZATION' AND status = 'ACTIVE'", BigDecimal.class, accountId, expenseId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEffectiveAmount) {
        BigDecimal used = utilized(accountId, expenseId);
        if (used.signum() > 0 && !CashReferenceMath.fits(newEffectiveAmount, used, BigDecimal.ZERO)) {
            throw new ConflictException(RECORD_REFERENCED_CODE, "The expense is covered by fund utilizations for " + used.toPlainString() + " and the change would leave it at " + newEffectiveAmount.toPlainString()
                    + "; cancel or replace those utilizations first.");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseAmountChange(Long accountId, Long expenseId, BigDecimal newAmount) {
        BigDecimal used = utilized(accountId, expenseId);
        if (used.signum() == 0) {
            return;
        }
        BigDecimal effective = jdbc.query("SELECT CASE WHEN e.reconciled_debt_payment_id IS NULL THEN ? WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' "
                        + "THEN ? - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0) ELSE 0 END FROM expenses e WHERE e.account_id = ? AND e.id = ?",
                (rs, n) -> rs.getBigDecimal(1), newAmount, newAmount, accountId, expenseId).stream().findFirst().orElse(newAmount);
        requireExpenseCanChange(accountId, expenseId, effective);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseReconciliation(Long accountId, Long expenseId, Long debtPaymentId, String differenceTreatment) {
        BigDecimal used = utilized(accountId, expenseId);
        if (used.signum() == 0) {
            return;
        }
        BigDecimal effective = "PAYMENT_PLUS_EXCESS".equals(differenceTreatment)
                ? jdbc.query("SELECT e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = ?), 0) FROM expenses e WHERE e.account_id = ? AND e.id = ?",
                        (rs, n) -> rs.getBigDecimal(1), debtPaymentId, accountId, expenseId).stream().findFirst().orElse(BigDecimal.ZERO)
                : BigDecimal.ZERO;
        requireExpenseCanChange(accountId, expenseId, effective);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireTransferNotReferenced(Long accountId, Long transferId) {
        Boolean referenced = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM fund_movements WHERE account_id = ? AND (transfer_id = ? OR card_payment_transfer_id = ?) AND status = 'ACTIVE')", Boolean.class, accountId, transferId, transferId);
        if (Boolean.TRUE.equals(referenced)) {
            throw new ConflictException(TRANSFER_REFERENCED_CODE, "The transfer is referenced by active fund movements (contributions or card payment withdrawals); cancel or replace those movements first.");
        }
    }
}
