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
        Long financialAccountId
) {

    public CreateIncomeCommand(Long accountId, Long participantId, Long categoryId, String description, Money amount, LocalDate incomeDate) {
        this(accountId, participantId, categoryId, description, amount, incomeDate, null);
    }
}
