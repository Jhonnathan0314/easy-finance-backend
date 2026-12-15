package com.easyfinance.income.application.command;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record UpdateIncomeCommand(
        Long accountId,
        Long incomeId,
        Long participantId,
        Long categoryId,
        String description,
        Money amount,
        LocalDate incomeDate,
        Long financialAccountId,
        FinancialPeriodChoice financialPeriod
) {

    public UpdateIncomeCommand(Long accountId, Long incomeId, Long participantId, Long categoryId, String description, Money amount, LocalDate incomeDate) {
        this(accountId, incomeId, participantId, categoryId, description, amount, incomeDate, null, null);
    }

    public UpdateIncomeCommand(Long accountId, Long incomeId, Long participantId, Long categoryId, String description, Money amount, LocalDate incomeDate, Long financialAccountId) {
        this(accountId, incomeId, participantId, categoryId, description, amount, incomeDate, financialAccountId, null);
    }
}
