package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Cash-flow summary. {@code incomeBasis} decides what {@code totalIncome}/{@code netCashflow} mean: ASSIGNED = incomes of the financial period (effective period: explicit
 * assignment or reception month + 1; membership = start of the label's window in [from,to]); RECEIVED = incomes by received date (real cash). Expenses and debt
 * payments are always by their own date. {@code receivedIncome}, {@code assignedIncome} and {@code netReceivedCashflow} are always present once the basis is applied.
 */
public record CashflowSummaryResponse(
        Long accountId,
        LocalDate from,
        LocalDate to,
        BigDecimal totalIncome,
        BigDecimal totalSimpleExpenseOutflow,
        BigDecimal totalDebtPaymentOutflow,
        BigDecimal totalOutflow,
        BigDecimal netCashflow,
        BigDecimal totalDebtPaymentAlreadyWithheld,
        ReconciliationSummary reconciliation,
        Instant generatedAt,
        IncomeBridge incomeBridge,
        String incomeBasis,
        BigDecimal receivedIncome,
        BigDecimal assignedIncome,
        BigDecimal netReceivedCashflow
) {
    public CashflowSummaryResponse(
            Long accountId, LocalDate from, LocalDate to, BigDecimal totalIncome, BigDecimal totalSimpleExpenseOutflow,
            BigDecimal totalDebtPaymentOutflow, BigDecimal totalOutflow, BigDecimal netCashflow,
            BigDecimal totalDebtPaymentAlreadyWithheld, ReconciliationSummary reconciliation, Instant generatedAt, IncomeBridge incomeBridge
    ) {
        this(accountId, from, to, totalIncome, totalSimpleExpenseOutflow, totalDebtPaymentOutflow, totalOutflow, netCashflow,
                totalDebtPaymentAlreadyWithheld, reconciliation, generatedAt, incomeBridge, "RECEIVED", totalIncome, null, netCashflow);
    }

    public CashflowSummaryResponse(
            Long accountId, LocalDate from, LocalDate to, BigDecimal totalIncome, BigDecimal totalSimpleExpenseOutflow,
            BigDecimal totalDebtPaymentOutflow, BigDecimal totalOutflow, BigDecimal netCashflow,
            BigDecimal totalDebtPaymentAlreadyWithheld, ReconciliationSummary reconciliation, Instant generatedAt
    ) {
        this(accountId, from, to, totalIncome, totalSimpleExpenseOutflow, totalDebtPaymentOutflow, totalOutflow, netCashflow,
                totalDebtPaymentAlreadyWithheld, reconciliation, generatedAt, null);
    }

    public CashflowSummaryResponse(
            Long accountId, LocalDate from, LocalDate to, BigDecimal totalIncome, BigDecimal totalSimpleExpenseOutflow,
            BigDecimal totalDebtPaymentOutflow, BigDecimal totalOutflow, BigDecimal netCashflow,
            BigDecimal totalDebtPaymentAlreadyWithheld, Instant generatedAt
    ) {
        this(accountId, from, to, totalIncome, totalSimpleExpenseOutflow, totalDebtPaymentOutflow, totalOutflow, netCashflow,
                totalDebtPaymentAlreadyWithheld, ReconciliationSummary.empty(), generatedAt);
    }

    /** Applies the income basis to a response built by received date: the bridge supplies the assigned figure; outflows are untouched. */
    public CashflowSummaryResponse withIncomeBasis(boolean received, IncomeBridge bridge) {
        BigDecimal receivedValue = totalIncome;
        BigDecimal assignedValue = bridge.assigned();
        BigDecimal income = received ? receivedValue : assignedValue;
        return new CashflowSummaryResponse(accountId, from, to, income, totalSimpleExpenseOutflow, totalDebtPaymentOutflow, totalOutflow, income.subtract(totalOutflow),
                totalDebtPaymentAlreadyWithheld, reconciliation, generatedAt, bridge, received ? "RECEIVED" : "ASSIGNED", receivedValue, assignedValue, receivedValue.subtract(totalOutflow));
    }
}
