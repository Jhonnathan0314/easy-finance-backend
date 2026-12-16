package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;

public record CreateAnnualSubBudgetBaseCommand(
        String name,
        Long categoryId,
        Money plannedAmount,
        Long participantId
) {
    public CreateAnnualSubBudgetBaseCommand(String name, Long categoryId, Money plannedAmount) {
        this(name, categoryId, plannedAmount, null);
    }
}

