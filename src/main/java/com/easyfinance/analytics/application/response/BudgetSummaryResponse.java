package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Period fields: the snapshot of the budget when it exists, else the range of the requested mode (null in the adapter, filled by the use case). */
public record BudgetSummaryResponse(
        Long accountId,
        Integer year,
        Integer month,
        Long budgetId,
        BigDecimal expectedAmount,
        BigDecimal paidAmount,
        BigDecimal pendingAmount,
        Long impactsCount,
        Long paidImpactsCount,
        Long activeImpactsCount,
        Long subBudgetsCount,
        String periodType,
        LocalDate periodStart,
        LocalDate periodEnd
) {
    public BudgetSummaryResponse(Long accountId, Integer year, Integer month, Long budgetId, BigDecimal expectedAmount, BigDecimal paidAmount,
                                 BigDecimal pendingAmount, Long impactsCount, Long paidImpactsCount, Long activeImpactsCount, Long subBudgetsCount) {
        this(accountId, year, month, budgetId, expectedAmount, paidAmount, pendingAmount, impactsCount, paidImpactsCount, activeImpactsCount,
                subBudgetsCount, null, null, null);
    }

    public BudgetSummaryResponse withPeriod(String periodType, LocalDate periodStart, LocalDate periodEnd) {
        return new BudgetSummaryResponse(accountId, year, month, budgetId, expectedAmount, paidAmount, pendingAmount, impactsCount, paidImpactsCount,
                activeImpactsCount, subBudgetsCount, periodType, periodStart, periodEnd);
    }
}
