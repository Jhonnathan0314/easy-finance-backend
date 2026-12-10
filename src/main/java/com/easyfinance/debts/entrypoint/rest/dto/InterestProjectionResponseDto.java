package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "Read-only simulation of an extra capital payment. No settlement date nor remaining instalments are projected.")
public record InterestProjectionResponseDto(
        BigDecimal currentBalance,
        BigDecimal periodicInterestRate,
        BigDecimal expectedInterest,
        @Schema(nullable = true) BigDecimal extraCapital,
        @Schema(nullable = true) BigDecimal balanceAfter,
        @Schema(nullable = true) BigDecimal expectedInterestAfter,
        @Schema(nullable = true) BigDecimal monthlySaving
) {
}
