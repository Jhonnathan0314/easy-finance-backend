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
        @Schema(allowableValues = {"NONE"}, description = "Defaults to NONE. CASH_INFLOW is rejected (422) in this phase.") String cashEffect,
        @Size(max = 1000) String notes,
        @NotBlank @Size(min = 8, max = 100) @Pattern(regexp = "^\\s*\\S(?:.{6,98}\\S)\\s*$", message = "must have 8 to 100 characters after trimming")
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "REQUIRED idempotency key (8-100 chars; one UUID per user intent, reused on retries). Missing or blank gives 400 VALIDATION_ERROR (field idempotencyKey). Same key + same content on the same debt returns the existing movement (200); same key with different content gives 409 CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT.") String idempotencyKey
) {
}
