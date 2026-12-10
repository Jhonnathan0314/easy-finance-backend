package com.easyfinance.expenses.domain.model;

/**
 * EF-04: derived (never persisted) financial state of an INSTALLMENT purchase, computed from the associated debt.
 * It is independent of the recorded {@link ExpensePaymentState} (historical, always PENDING for installment purchases),
 * of the {@link ExpenseStatus} (record lifecycle) and of the debt state (ACTIVE, PAID, CANCELLED).
 */
public enum InstallmentFinancialState {
    /** Active debt without amortized capital (interest-only payments do not change the state). */
    PENDING,
    /** Active debt with 0 &lt; amortized capital &lt; original capital. */
    PARTIALLY_PAID,
    /** Debt PAID, capital fully amortized and zero balance. */
    SETTLED,
    /** Cancelled debt (never settled) or cancelled purchase consistently linked to a cancelled debt. */
    NO_ACTIVE_OBLIGATION,
    /** Missing debt or data that contradicts the domain invariants. */
    REQUIRES_REVIEW
}
