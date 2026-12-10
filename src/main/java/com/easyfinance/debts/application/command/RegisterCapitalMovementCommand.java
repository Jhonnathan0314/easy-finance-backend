package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record RegisterCapitalMovementCommand(
        Long accountId,
        Long debtId,
        CapitalMovementType movementType,
        Money amount,
        LocalDate movementDate,
        CapitalMovementDatePrecision datePrecision,
        CapitalMovementCashEffect cashEffect,
        String notes,
        String idempotencyKey
) {
    public RegisterCapitalMovementCommand(
            Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, String notes
    ) {
        this(accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, notes, null);
    }
}
