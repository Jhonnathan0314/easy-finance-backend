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
        BigDecimal totalDebtRemaining,
        BigDecimal totalDebtPaidInMonth,
        Long activeDebtsCount,
        Long paidDebtsCount,
        BigDecimal budgetExpected,
        BigDecimal budgetPaid,
        BigDecimal budgetPending,
        @Schema(description = "Informational EF-03 reconciliation figures (all non-negative, not necessarily additive). Zero when the period has no reconciliations.")
        ReconciliationSummaryDto reconciliation,
        Instant generatedAt
) {
}
