package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record CreateManualDebtBudgetPlanCommand(
        Long accountId,
        Long debtId,
        Long participantId,
        String debtName,
        Long categoryId,
        Integer installmentCount,
        Money installmentAmount,
        LocalDate firstInstallmentDate,
        LocalDate effectiveDate
) {
    public CreateManualDebtBudgetPlanCommand(Long accountId, Long debtId, Long participantId, String debtName,
                                             Integer installmentCount, Money installmentAmount, LocalDate firstInstallmentDate) {
        this(accountId, debtId, participantId, debtName, null, installmentCount, installmentAmount, firstInstallmentDate, null);
    }
}
