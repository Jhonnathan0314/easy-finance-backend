package com.easyfinance.cards.infrastructure.persistence;

import com.easyfinance.shared.application.CardReferenceGuardPort;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.infrastructure.cashreference.CashReferenceMath;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;

/** JDBC implementation of the record-side card guard. Does nothing when nothing references the expense (legacy intact). */
@Component
public class JdbcCardReferenceGuardAdapter implements CardReferenceGuardPort {

    private final JdbcTemplate jdbc;

    public JdbcCardReferenceGuardAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Refunds and classifications are two independent accumulations over the same effective amount: the strictest one rules. */
    private BigDecimal referenced(Long accountId, Long expenseId) {
        jdbc.query("SELECT id FROM expenses WHERE account_id = ? AND id = ? FOR UPDATE", rs -> {
        }, accountId, expenseId);
        return jdbc.queryForObject("SELECT COALESCE(MAX(s), 0) FROM (SELECT SUM(amount) AS s FROM card_movements WHERE account_id = ? AND expense_id = ? AND status = 'ACTIVE' "
                + "GROUP BY (kind = 'REFUND')) t", BigDecimal.class, accountId, expenseId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEffectiveAmount) {
        BigDecimal used = referenced(accountId, expenseId);
        if (used.signum() > 0 && !CashReferenceMath.fits(newEffectiveAmount, used, BigDecimal.ZERO)) {
            throw new ConflictException(RECORD_REFERENCED_CODE, "The card expense is referenced by card movements (refunds / classified charges) for " + used.toPlainString() + " and the change would leave it at "
                    + newEffectiveAmount.toPlainString() + "; cancel those card movements first.");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireExpenseAmountChange(Long accountId, Long expenseId, BigDecimal newAmount) {
        BigDecimal used = referenced(accountId, expenseId);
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
        BigDecimal used = referenced(accountId, expenseId);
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
    public void requireExpensePlacementUnchanged(Long accountId, Long expenseId, Long newPaymentMethodId, LocalDate newDate) {
        if (referenced(accountId, expenseId).signum() == 0) {
            return;
        }
        Boolean moves = jdbc.queryForObject("SELECT (?::bigint IS NOT NULL AND payment_method_id IS DISTINCT FROM ?::bigint) OR (?::date IS NOT NULL AND expense_date IS DISTINCT FROM ?::date) FROM expenses WHERE account_id = ? AND id = ?",
                Boolean.class, newPaymentMethodId, newPaymentMethodId, newDate == null ? null : Date.valueOf(newDate), newDate == null ? null : Date.valueOf(newDate), accountId, expenseId);
        if (Boolean.TRUE.equals(moves)) {
            throw new ConflictException(RECORD_REFERENCED_CODE, "The card expense is referenced by card movements; its payment method and date cannot change. Cancel those card movements first.");
        }
    }
}
