package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;
import java.time.Instant;

public record MonthlySummaryResponse(
        Long accountId,
        Integer year,
        Integer month,
        BigDecimal totalIncome,
        BigDecimal totalExpenses,
        BigDecimal netBalance,
        BigDecimal netCashBalance,
        BigDecimal totalDebtRemaining,
        BigDecimal totalDebtPaidInMonth,
        Long activeDebtsCount,
        Long paidDebtsCount,
        BigDecimal budgetExpected,
        BigDecimal budgetPaid,
        BigDecimal budgetPending,
        ReconciliationSummary reconciliation,
        Instant generatedAt
) {
    public MonthlySummaryResponse(
            Long accountId, Integer year, Integer month, BigDecimal totalIncome, BigDecimal totalExpenses, BigDecimal netBalance,
            BigDecimal netCashBalance, BigDecimal totalDebtRemaining, BigDecimal totalDebtPaidInMonth, Long activeDebtsCount,
            Long paidDebtsCount, BigDecimal budgetExpected, BigDecimal budgetPaid, BigDecimal budgetPending, Instant generatedAt
    ) {
        this(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining, totalDebtPaidInMonth,
                activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, ReconciliationSummary.empty(), generatedAt);
    }
}
