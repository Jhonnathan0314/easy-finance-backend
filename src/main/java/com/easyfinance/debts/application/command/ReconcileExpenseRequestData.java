package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;

import java.util.Set;

/** Explicit user decision to reconcile an existing expense with a debt payment (EF-03). */
public record ReconcileExpenseRequestData(
        Long expenseId,
        String reason,
        ReconciliationDifferenceTreatment differenceTreatment,
        Set<String> acknowledgedDifferences,
        String previewFingerprint
) {
}
