package com.easyfinance.debts.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtCapitalMovementResponse(
        Long id,
        Long debtId,
        String movementType,
        BigDecimal amount,
        String currency,
        LocalDate movementDate,
        String datePrecision,
        String cashEffect,
        String status,
        String notes,
        Instant createdAt,
        String idempotencyKey
) {
    public DebtCapitalMovementResponse(
            Long id, Long debtId, String movementType, BigDecimal amount, String currency, LocalDate movementDate,
            String datePrecision, String cashEffect, String status, String notes, Instant createdAt
    ) {
        this(id, debtId, movementType, amount, currency, movementDate, datePrecision, cashEffect, status, notes, createdAt, null);
    }
}
