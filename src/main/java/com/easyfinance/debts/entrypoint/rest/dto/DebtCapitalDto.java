package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "Capital block of an INTEREST_ONLY debt.")
public record DebtCapitalDto(
        @Schema(description = "ACTIVE INITIAL_PRINCIPAL movement amount.") BigDecimal initialPrincipal,
        @Schema(description = "Sum of ACTIVE ADDITIONAL_DISBURSEMENT movements.") BigDecimal additionalDisbursementsTotal,
        @Schema(description = "Sum of ACTIVE movements; equals totalAmount when consistent.") BigDecimal totalDisbursed,
        @Schema(description = "Sum of capital of ACTIVE payments.") BigDecimal capitalAmortized,
        @Schema(description = "totalAmount - capitalAmortized; equals remainingAmount when consistent.") BigDecimal pendingCapital,
        @Schema(description = "totalDisbursed == totalAmount and pendingCapital == remainingAmount.") boolean consistent
) {
}
