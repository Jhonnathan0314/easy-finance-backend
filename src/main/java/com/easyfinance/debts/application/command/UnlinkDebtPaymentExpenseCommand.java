package com.easyfinance.debts.application.command;

/**
 * {@code expectedExpenseId} and {@code expectedReconciledAt} identify the link the user reviewed: if the current link is
 * different (it was unlinked and re-created meanwhile), the request is rejected with 409 instead of removing it.
 */
public record UnlinkDebtPaymentExpenseCommand(Long accountId, Long debtId, Long paymentId, String reason, Long expectedExpenseId, java.time.Instant expectedReconciledAt) {
}
