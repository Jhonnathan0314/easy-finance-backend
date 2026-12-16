package com.easyfinance.budgets.application.response;

import java.util.List;

public record AnnualBudgetResponse(
        Long accountId,
        Integer year,
        List<BudgetResponse> createdBudgets,
        int createdMonthCount,
        int reusedMonthCount,
        int preservedSubBudgetCount,
        int preservedSubBudgetDifferentAmountCount,
        String message
) {
    public AnnualBudgetResponse(Long accountId, Integer year, List<BudgetResponse> createdBudgets) {
        this(accountId, year, createdBudgets, createdBudgets == null ? 0 : createdBudgets.size(), 0, 0, 0, null);
    }
}

