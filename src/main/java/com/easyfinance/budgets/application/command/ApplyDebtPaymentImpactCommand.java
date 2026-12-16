package com.easyfinance.budgets.application.command;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record ApplyDebtPaymentImpactCommand(
        Long accountId,
        Long debtId,
        Money amount,
        boolean debtFullySettled,
        LocalDate settlementDate,
        boolean tolerateMissingImpact
) {
    public ApplyDebtPaymentImpactCommand(Long accountId, Long debtId, Money amount, boolean debtFullySettled, LocalDate settlementDate) {
        this(accountId, debtId, amount, debtFullySettled, settlementDate, false);
    }
}
