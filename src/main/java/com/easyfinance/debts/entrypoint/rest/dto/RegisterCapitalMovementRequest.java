package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record RegisterCapitalMovementRequest(
        @NotBlank @Schema(allowableValues = {"ADDITIONAL_DISBURSEMENT"}) String movementType,
        @NotNull @DecimalMin("0.01") BigDecimal amount,
        LocalDate movementDate,
        @Schema(allowableValues = {"EXACT", "APPROXIMATE", "UNKNOWN"}, description = "Defaults to UNKNOWN.") String datePrecision,
        @Schema(allowableValues = {"NONE", "CASH_INFLOW"}, description = "Defaults to NONE (historical record, no cash). CASH_INFLOW (EF-09) registers a loan received that enters the liquidity of the financial account the payment method resolves to; it requires datePrecision EXACT + movementDate (not in the future, after the opening of that account), paymentMethodId and participantId, otherwise 422 CAPITAL_MOVEMENT_CASH_NOT_READY / CAPITAL_MOVEMENT_CASH_BEFORE_OPENING.") String cashEffect,
        @Size(max = 1000) String notes,
        @Schema(nullable = true, description = "EF-09. Payment method that received the money (CASH_INFLOW only; active, not a credit card).") Long paymentMethodId,
        @Schema(nullable = true, description = "EF-09. Active participant that received the money (CASH_INFLOW only).") Long participantId,
        @Schema(nullable = true, allowableValues = {"ALREADY_RECORDED_ELSEWHERE", "NON_CASH", "HISTORICAL_PRE_REGISTRATION"}, description = "EF-09. Only with cashEffect NONE: why there is no cash effect.") String cashNoneReason,
        @Schema(nullable = true, description = "EF-09. Only with cashNoneReason ALREADY_RECORDED_ELSEWHERE: {kind: EF_INCOME, id} of the ACTIVE income where the loan was already recorded; that income is reclassified as loan proceeds (not operating income) in the EF-09 indicators.") CashReference cashReference,
        @NotBlank @Size(min = 8, max = 100) @Pattern(regexp = "^\\s*\\S(?:.{6,98}\\S)\\s*$", message = "must have 8 to 100 characters after trimming")
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "REQUIRED idempotency key (8-100 chars; one UUID per user intent, reused on retries). Missing or blank gives 400 VALIDATION_ERROR (field idempotencyKey). Same key + same content on the same debt returns the existing movement (200); same key with different content gives 409 CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT.") String idempotencyKey
) {

    public RegisterCapitalMovementRequest(String movementType, BigDecimal amount, LocalDate movementDate, String datePrecision, String cashEffect, String notes, String idempotencyKey) {
        this(movementType, amount, movementDate, datePrecision, cashEffect, notes, null, null, null, null, idempotencyKey);
    }

    public record CashReference(@Schema(allowableValues = {"EF_INCOME"}) String kind, Long id) {
    }
}
