package com.easyfinance.expenses.domain.model;

/** State of the debt associated to an installment purchase, as seen by the expenses module. */
public enum InstallmentDebtState {
    ACTIVE,
    PAID,
    CANCELLED
}
