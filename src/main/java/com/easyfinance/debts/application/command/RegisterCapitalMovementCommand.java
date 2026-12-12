package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.CapitalMovementCash;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

/** {@code idempotencyKey} is REQUIRED (8-100 chars after trimming); the use case rejects a missing one without writing. */
public record RegisterCapitalMovementCommand(
        Long accountId,
        Long debtId,
        CapitalMovementType movementType,
        Money amount,
        LocalDate movementDate,
        CapitalMovementDatePrecision datePrecision,
        CapitalMovementCashEffect cashEffect,
        String notes,
        String idempotencyKey,
        CapitalMovementCash cash
) {
    public RegisterCapitalMovementCommand(
            Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, String notes, String idempotencyKey
    ) {
        this(accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, notes, idempotencyKey, CapitalMovementCash.EMPTY);
    }
}
