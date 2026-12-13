package com.easyfinance.shared.application;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * EF-11 integrity, record side: an expense that ACTIVE card movements reference (a REFUND of it, or a charge classified over it) cannot be cancelled, reduced below what is referenced, reconciled in a way
 * that lowers its effective amount, or moved to another payment method / date (that would change the card or the date the references rely on). Independent of the EF-09 and EF-10 guards.
 * Locking: the expense row FOR UPDATE is taken before the sums are read (card writers lock the card account, then the expense, in the same order).
 */
public interface CardReferenceGuardPort {

    String RECORD_REFERENCED_CODE = "RECORD_REFERENCED_BY_CARD";

    void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEffectiveAmount);

    void requireExpenseAmountChange(Long accountId, Long expenseId, BigDecimal newAmount);

    void requireExpenseReconciliation(Long accountId, Long expenseId, Long debtPaymentId, String differenceTreatment);

    /** Moving the expense to another payment method or date while it is referenced. */
    void requireExpensePlacementUnchanged(Long accountId, Long expenseId, Long newPaymentMethodId, LocalDate newDate);
}
