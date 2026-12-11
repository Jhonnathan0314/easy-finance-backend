package com.easyfinance.budgets.application.command;

import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.periods.domain.PeriodType;

/** {@code periodType} is an optional disambiguation: a different type than the stored budget of that label is a 409 BUDGET_PERIOD_TYPE_CONFLICT. */
public record UpsertBudgetCommand(
        Long accountId,
        Integer year,
        Integer month,
        String name,
        BudgetStatus status,
        PeriodType periodType
) {
    public UpsertBudgetCommand(Long accountId, Integer year, Integer month, String name, BudgetStatus status) {
        this(accountId, year, month, name, status, null);
    }
}
