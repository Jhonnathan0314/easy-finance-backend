package com.easyfinance.debts.entrypoint.rest.dto;

public record RegisterCapitalMovementResponseDto(
        DebtCapitalMovementDto movement,
        DebtResponseDto debt,
        @io.swagger.v3.oas.annotations.media.Schema(description = "true when an idempotent retry (same key and content) returned the already existing movement (HTTP 200 instead of 201); nothing new is written.") boolean replayed
) {
}
