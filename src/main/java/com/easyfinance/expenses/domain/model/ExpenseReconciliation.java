package com.easyfinance.expenses.domain.model;

import java.time.Instant;

/** Reconciliation of an expense with a debt payment (EF-03). Monetary amounts are derived, never stored here. */
public record ExpenseReconciliation(
        Long debtPaymentId,
        ReconciliationDifferenceTreatment differenceTreatment,
        Instant reconciledAt,
        Long reconciledBy
) {
}
