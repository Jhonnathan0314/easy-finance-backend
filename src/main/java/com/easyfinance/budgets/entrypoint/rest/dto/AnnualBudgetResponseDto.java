package com.easyfinance.budgets.entrypoint.rest.dto;

import java.util.List;

public record AnnualBudgetResponseDto(
        Long accountId,
        Integer year,
        List<BudgetResponseDto> createdBudgets,
        int createdMonthCount,
        int reusedMonthCount,
        int preservedSubBudgetCount,
        int preservedSubBudgetDifferentAmountCount,
        String message
) {
    public AnnualBudgetResponseDto(Long accountId, Integer year, List<BudgetResponseDto> createdBudgets) {
        this(accountId, year, createdBudgets, createdBudgets == null ? 0 : createdBudgets.size(), 0, 0, 0, null);
    }
}

