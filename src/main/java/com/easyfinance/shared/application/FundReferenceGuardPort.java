package com.easyfinance.shared.application;

import java.math.BigDecimal;

/**
 * EF-10 integrity, record side: an expense that fund UTILIZATIONS reference, and a transfer that TRANSFERRED fund contributions reference, cannot be cancelled, reduced below what is
 * referenced, reconciled in a way that lowers its effective amount, or (transfers) cancelled while a contribution still references it. Records without references are untouched
 * (legacy intact). Independent of {@link CashReferenceGuardPort} (which guards the EF-09 references): the two accumulations never mix and neither changes the other.
 *
 * <p>Locking: the writer holds the record row (expense FOR UPDATE / the transfer's financial accounts FOR UPDATE) BEFORE calling; fund writers lock fund -> held financial account (FOR SHARE) -> expense,
 * so the sums read here (READ COMMITTED, after the lock) always include any committed utilization / contribution, and no lock-order cycle exists.
 */
public interface FundReferenceGuardPort {

    String RECORD_REFERENCED_CODE = "RECORD_REFERENCED_BY_FUND";
    String TRANSFER_REFERENCED_CODE = "TRANSFER_REFERENCED_BY_FUND";

    /** 409 {@link #RECORD_REFERENCED_CODE} when the ACTIVE utilizations that reference the expense add up to more than {@code newEffectiveAmount} (ZERO when it is cancelled). */
    void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEffectiveAmount);

    /** Edit of the amount of the expense: the effective amount after the change (EF-03 aware) must still cover the utilizations. */
    void requireExpenseAmountChange(Long accountId, Long expenseId, BigDecimal newAmount);

    /** EF-03 reconciliation: computes the effective amount the expense would have (PAYMENT_PLUS_EXCESS: amount - payment; PAYMENT_ONLY: 0) and applies the same rule. */
    void requireExpenseReconciliation(Long accountId, Long expenseId, Long debtPaymentId, String differenceTreatment);

    /** 409 {@link #TRANSFER_REFERENCED_CODE} when at least one ACTIVE fund contribution references the transfer. */
    void requireTransferNotReferenced(Long accountId, Long transferId);
}
