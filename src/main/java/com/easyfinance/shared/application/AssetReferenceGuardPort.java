package com.easyfinance.shared.application;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * EF-12 integrity, record side: an expense that an ACTIVE asset capitalization references (ACQUISITION / IMPROVEMENT / MAINTENANCE), or an income that an ACTIVE asset disposal references as proceeds, can no
 * longer be cancelled, reconciled, or edited in its amount, date or payment method (the references rely on them): 409 {@link #RECORD_REFERENCED_CODE}. Records without references are untouched (legacy intact).
 * Independent of the EF-09 / EF-10 / EF-11 guards. The record row is locked FOR UPDATE before the references are read (the asset writers lock asset -> expense / income by id, so no lock-order cycle exists).
 */
public interface AssetReferenceGuardPort {

    String RECORD_REFERENCED_CODE = "RECORD_REFERENCED_BY_ASSET";

    /** Cancelling or reconciling the expense (its effective amount / status would change). */
    void requireExpenseNotReferenced(Long accountId, Long expenseId);

    /** Editing the expense: any amount, date or payment method different from the current one (null = untouched) is refused while it is referenced. */
    void requireExpenseUnchanged(Long accountId, Long expenseId, BigDecimal newAmount, LocalDate newDate, Long newPaymentMethodId);

    void requireIncomeNotReferenced(Long accountId, Long incomeId);

    void requireIncomeUnchanged(Long accountId, Long incomeId, BigDecimal newAmount, LocalDate newDate);

    /** Amount of the expense that ACTIVE ACQUISITION / IMPROVEMENT capitalizations reclassify (for the accumulated guards of the other reclassifiers). Does not lock. */
    BigDecimal capitalizedOnExpense(Long accountId, Long expenseId);

    /** Amount of the income that ACTIVE disposals reclassify as sale proceeds. Does not lock. */
    BigDecimal disposedOnIncome(Long accountId, Long incomeId);
}
