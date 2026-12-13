package com.easyfinance.shared.infrastructure.cashreference;

import com.easyfinance.shared.application.CashReferenceGuardPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/** JDBC implementation: the record row is locked FOR UPDATE, then the ACTIVE referencing movements are summed (see the port for the lock order). */
@Component
public class JdbcCashReferenceGuardAdapter implements CashReferenceGuardPort {

    /** (active, effective amount). Expense effective amount = EF-03 net, the same expression as v_fe_expense_base. */
    private record Locked(boolean active, BigDecimal effective) {
    }

    private final JdbcTemplate jdbc;

    public JdbcCashReferenceGuardAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private Locked lock(Long accountId, RecordKind kind, Long recordId, boolean forUpdate) {
        List<Locked> rows;
        if (kind == RecordKind.EXPENSE) {
            // lock the expense row only (FOR UPDATE OF e); the reconciled payment is read, never locked here
            rows = jdbc.query("""
                    SELECT (e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type <> 'DEBT_PAYMENT') AS active,
                           (CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount
                                 WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - COALESCE((SELECT p.amount FROM debt_payments p WHERE p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id), 0)
                                 ELSE 0 END) AS effective
                    FROM expenses e WHERE e.account_id = ? AND e.id = ?""" + (forUpdate ? " FOR UPDATE OF e" : ""), (rs, n) -> new Locked(rs.getBoolean("active"), rs.getBigDecimal("effective")), accountId, recordId);
        } else {
            rows = jdbc.query("SELECT (i.status = 'ACTIVE') AS active, i.amount AS effective FROM incomes i WHERE i.account_id = ? AND i.id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                    (rs, n) -> new Locked(rs.getBoolean("active"), rs.getBigDecimal("effective")), accountId, recordId);
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Sum of the ACTIVE movements that reference the record, the same population as v_fe_expense_refs / v_fe_income_refs. */
    private BigDecimal referenced(Long accountId, RecordKind kind, Long recordId, Long excludeReceivableMovementId) {
        BigDecimal sum;
        if (kind == RecordKind.EXPENSE) {
            sum = jdbc.queryForObject("""
                    SELECT COALESCE(SUM(r.capital_amount), 0) FROM receivable_movements r
                    WHERE r.account_id = ? AND r.status = 'ACTIVE' AND r.movement_type = 'DISBURSEMENT' AND r.cash_effect = 'NONE' AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE'
                      AND r.cash_reference_kind = 'EF_EXPENSE' AND r.cash_reference_id = ? AND (CAST(? AS bigint) IS NULL OR r.id <> CAST(? AS bigint))
                    """, BigDecimal.class, accountId, recordId, excludeReceivableMovementId, excludeReceivableMovementId);
        } else {
            sum = jdbc.queryForObject("""
                    SELECT COALESCE((SELECT SUM(m.amount) FROM debt_capital_movements m
                                     WHERE m.account_id = ? AND m.status = 'ACTIVE' AND m.cash_effect = 'NONE' AND m.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE'
                                       AND m.cash_reference_kind = 'EF_INCOME' AND m.cash_reference_id = ?), 0)
                         + COALESCE((SELECT SUM(r.capital_amount + r.interest_amount) FROM receivable_movements r
                                     WHERE r.account_id = ? AND r.status = 'ACTIVE' AND r.movement_type = 'COLLECTION' AND r.cash_effect = 'NONE' AND r.cash_none_reason = 'ALREADY_RECORDED_ELSEWHERE'
                                       AND r.cash_reference_kind = 'EF_INCOME' AND r.cash_reference_id = ? AND (CAST(? AS bigint) IS NULL OR r.id <> CAST(? AS bigint))), 0)
                    """, BigDecimal.class, accountId, recordId, accountId, recordId, excludeReceivableMovementId, excludeReceivableMovementId);
        }
        return sum == null ? BigDecimal.ZERO : sum;
    }

    /** Amount of the record reclassified by ACTIVE asset capitalizations (ACQUISITION / IMPROVEMENT) or disposals (sale proceeds). */
    private BigDecimal assetReclassified(Long accountId, RecordKind kind, Long recordId) {
        BigDecimal sum = kind == RecordKind.EXPENSE
                ? jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM asset_capitalizations WHERE account_id = ? AND expense_id = ? AND status = 'ACTIVE' AND treatment IN ('ACQUISITION', 'IMPROVEMENT')", BigDecimal.class, accountId, recordId)
                : jdbc.queryForObject("SELECT COALESCE(SUM(di.amount), 0) FROM asset_disposal_incomes di JOIN asset_disposals d ON d.account_id = di.account_id AND d.id = di.disposal_id "
                        + "WHERE di.account_id = ? AND di.income_id = ? AND d.status = 'ACTIVE'", BigDecimal.class, accountId, recordId);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireCapacity(Long accountId, RecordKind kind, Long recordId, BigDecimal adding, Long excludeReceivableMovementId) {
        check(accountId, kind, recordId, adding, excludeReceivableMovementId, true);
    }

    @Override
    public void previewCapacity(Long accountId, RecordKind kind, Long recordId, BigDecimal adding, Long excludeReceivableMovementId) {
        check(accountId, kind, recordId, adding, excludeReceivableMovementId, false);
    }

    private void check(Long accountId, RecordKind kind, Long recordId, BigDecimal adding, Long excludeReceivableMovementId, boolean forUpdate) {
        Locked record = lock(accountId, kind, recordId, forUpdate);
        if (record == null || !record.active()) {
            throw new BusinessRuleViolationException(NOT_FOUND_CODE, "The referenced " + label(kind) + " does not exist in this account or is not active.");
        }
        // EF-12: the asset capitalizations (expenses) / disposals (incomes) reclassify the same record: the accumulated guard is ONE (both directions)
        BigDecimal referenced = referenced(accountId, kind, recordId, excludeReceivableMovementId).add(assetReclassified(accountId, kind, recordId));
        if (!CashReferenceMath.fits(record.effective(), referenced, adding)) {
            throw new BusinessRuleViolationException(EXCEEDS_CODE, "The referenced " + label(kind) + " has an amount of " + record.effective().toPlainString() + ", of which "
                    + referenced.toPlainString() + " is already referenced by other active movements; this movement adds " + adding.toPlainString() + ".");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireRecordCanChange(Long accountId, RecordKind kind, Long recordId, BigDecimal newEffectiveAmount) {
        lock(accountId, kind, recordId, true);
        BigDecimal referenced = referenced(accountId, kind, recordId, null);
        if (referenced.signum() > 0 && !CashReferenceMath.fits(newEffectiveAmount, referenced, BigDecimal.ZERO)) {
            throw new ConflictException(REFERENCED_CODE, "The " + label(kind) + " is referenced by active loan / receivable movements for " + referenced.toPlainString()
                    + " and the change would leave it at " + newEffectiveAmount.toPlainString() + "; cancel or replace those movements first.");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isReferenced(Long accountId, RecordKind kind, Long recordId) {
        lock(accountId, kind, recordId, true);
        return referenced(accountId, kind, recordId, null).signum() > 0;
    }

    private static String label(RecordKind kind) {
        return kind == RecordKind.EXPENSE ? "expense" : "income";
    }
}
