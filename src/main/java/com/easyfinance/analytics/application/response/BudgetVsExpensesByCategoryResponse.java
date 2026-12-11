package com.easyfinance.analytics.application.response;

import java.time.LocalDate;
import java.util.List;

/** {@code from/to} and {@code periodStart/periodEnd} are the same range (the budget's snapshot when it exists). */
public record BudgetVsExpensesByCategoryResponse(
        Long accountId,
        Integer year,
        Integer month,
        LocalDate from,
        LocalDate to,
        List<BudgetVsExpensesCategoryItem> items,
        String periodType,
        LocalDate periodStart,
        LocalDate periodEnd
) {
    public BudgetVsExpensesByCategoryResponse(Long accountId, Integer year, Integer month, LocalDate from, LocalDate to, List<BudgetVsExpensesCategoryItem> items) {
        this(accountId, year, month, from, to, items, null, from, to);
    }
}
