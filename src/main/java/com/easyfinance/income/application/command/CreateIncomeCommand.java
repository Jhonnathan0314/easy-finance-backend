package com.easyfinance.income.application.command;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record CreateIncomeCommand(
        Long accountId,
        Long participantId,
        Long categoryId,
        String description,
        Money amount,
        LocalDate incomeDate,
        Long financialAccountId,
        FinancialPeriodChoice financialPeriod
) {

    public CreateIncomeCommand(Long accountId, Long participantId, Long categoryId, String description, Money amount, LocalDate incomeDate) {
        this(accountId, participantId, categoryId, description, amount, incomeDate, null, null);
    }

    public CreateIncomeCommand(Long accountId, Long participantId, Long categoryId, String description, Money amount, LocalDate incomeDate, Long financialAccountId) {
        this(accountId, participantId, categoryId, description, amount, incomeDate, financialAccountId, null);
    }
}
