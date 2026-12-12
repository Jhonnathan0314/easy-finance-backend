package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtCapitalMovementDto(
        Long id,
        Long debtId,
        @Schema(allowableValues = {"INITIAL_PRINCIPAL", "ADDITIONAL_DISBURSEMENT"}) String movementType,
        BigDecimal amount,
        String currency,
        @Schema(nullable = true) LocalDate movementDate,
        @Schema(allowableValues = {"EXACT", "APPROXIMATE", "UNKNOWN"}) String datePrecision,
        @Schema(allowableValues = {"NONE", "CASH_INFLOW"}) String cashEffect,
        @Schema(allowableValues = {"ACTIVE", "CANCELLED"}) String status,
        String notes,
        Instant createdAt,
        @Schema(nullable = true, description = "Idempotency key sent when the movement was registered (null when none).") String idempotencyKey,
        @Schema(nullable = true, description = "EF-09. Payment method that received the money (CASH_INFLOW only).") Long paymentMethodId,
        @Schema(nullable = true, description = "EF-09. Participant that received the money (CASH_INFLOW only).") Long participantId,
        @Schema(nullable = true, allowableValues = {"ALREADY_RECORDED_ELSEWHERE", "NON_CASH", "HISTORICAL_PRE_REGISTRATION"}, description = "EF-09. Declared reason for a movement without cash effect.") String cashNoneReason,
        @Schema(nullable = true, description = "EF-09. {kind: EF_INCOME, id}: income where the loan was already recorded (ALREADY_RECORDED_ELSEWHERE). Same object the request accepts.") RegisterCapitalMovementRequest.CashReference cashReference
) {
}
