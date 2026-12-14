package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

public record CreateSubBudgetCommand(
        Long accountId,
        Long budgetId,
        Long categoryId,
        Long participantId,
        String name,
        Money plannedAmount,
        CategoryBudgetScope categoryScope
) {
    public CreateSubBudgetCommand(Long accountId, Long budgetId, Long categoryId, Long participantId, String name, Money plannedAmount) {
        this(accountId, budgetId, categoryId, participantId, name, plannedAmount, CategoryBudgetScope.EXACT);
    }
}
