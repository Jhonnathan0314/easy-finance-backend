package com.easyfinance.debts.application.command;

public record ReconcileDebtPaymentExpenseCommand(
        Long accountId,
        Long debtId,
        Long paymentId,
        ReconcileExpenseRequestData data
) {
}
