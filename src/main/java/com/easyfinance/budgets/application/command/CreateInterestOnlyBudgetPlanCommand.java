package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record CreateInterestOnlyBudgetPlanCommand(
        Long accountId,
        Long debtId,
        Long participantId,
        String debtName,
        Long categoryId,
        Money expectedInterest,
        LocalDate effectiveDate
) {
    public CreateInterestOnlyBudgetPlanCommand(Long accountId, Long debtId, Long participantId, String debtName,
                                               Money expectedInterest, LocalDate effectiveDate) {
        this(accountId, debtId, participantId, debtName, null, expectedInterest, effectiveDate);
    }
}
