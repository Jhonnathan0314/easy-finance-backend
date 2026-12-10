package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

public record ReconciliationPreviewRequestDto(
        @NotNull Long expenseId,
        @Schema(nullable = true) ReconciliationDifferenceTreatmentDto differenceTreatment,
        @Schema(description = "Only for the debt-level preview of a payment that is not registered yet.", nullable = true)
        @Valid ProposedPaymentDto proposedPayment
) {
    public record ProposedPaymentDto(
            DebtPaymentTypeDto paymentType,
            @NotNull @DecimalMin("0.00") BigDecimal capitalAmount,
            @DecimalMin("0.00") BigDecimal interestAmount,
            @NotNull LocalDate paymentDate,
            Long participantId
    ) {
    }
}
