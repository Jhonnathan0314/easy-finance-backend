package com.easyfinance.expenses.application.response;

/** An expense together with the first reason (if any) that prevents reconciling it, evaluated on the expense alone. */
public record ExpenseReconciliationCandidate(ExpenseResponse expense, String blockingReason) {
}
