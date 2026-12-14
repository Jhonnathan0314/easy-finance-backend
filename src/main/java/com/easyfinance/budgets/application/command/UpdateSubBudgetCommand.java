package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

public record UpdateSubBudgetCommand(
        Long accountId,
        Long budgetId,
        Long subBudgetId,
        Long categoryId,
        Long participantId,
        String name,
        Money plannedAmount,
        CategoryBudgetScope categoryScope
) {
    public UpdateSubBudgetCommand(Long accountId, Long budgetId, Long subBudgetId, Long categoryId, Long participantId, String name, Money plannedAmount) {
        this(accountId, budgetId, subBudgetId, categoryId, participantId, name, plannedAmount, CategoryBudgetScope.EXACT);
    }
}
