package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

public record MonthlySummaryResponseDto(
        Long accountId,
        Integer year,
        Integer month,
        BigDecimal totalIncome,
        BigDecimal totalExpenses,
        @Schema(description = "Conceptual balance: total income minus ALL active expenses (including installment purchases and expenses linked to debt payments). Meaning unchanged.")
        BigDecimal netBalance,
        @Schema(description = "Approximate cash balance for the month: income minus paid simple expenses minus debt payments with cashflowTreatment=CASH_OUTFLOW. Same definition as cashflow-summary.netCashflow. NOT a real bank balance: card settlement dates and bank balances are not tracked.")
        BigDecimal netCashBalance,
        @Schema(description = "Sum of remainingAmount of the debts that are ACTIVE NOW. CURRENT balance (point-in-time at the moment the response is generated, see generatedAt), NOT the balance at the close of the queried period. It does not change with the queried month/range and is not reconstructed historically. Querying a past month returns today's balance.")
        BigDecimal totalDebtRemaining,
        @Schema(description = "Sum of ACTIVE debt payments dated within the queried month (historical, period-based).")
        BigDecimal totalDebtPaidInMonth,
        @Schema(description = "Number of debts whose state is ACTIVE NOW (current state, not the state at the close of the queried month).")
        Long activeDebtsCount,
        @Schema(description = "Number of debts whose state is PAID NOW (current state, not the state at the close of the queried month).")
        Long paidDebtsCount,
        BigDecimal budgetExpected,
        BigDecimal budgetPaid,
        BigDecimal budgetPending,
        @Schema(description = "Informational EF-03 reconciliation figures (all non-negative, not necessarily additive). Zero when the period has no reconciliations.")
        ReconciliationSummaryDto reconciliation,
        @Schema(description = "Moment the response was generated: the reference instant of the current debt balances and counts.")
        Instant generatedAt
) {
}
