package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "amountDifference and daysDifference are signed (expense minus payment).")
public record ReconciliationDifferencesDto(
        BigDecimal amountDifference,
        long daysDifference,
        boolean monthDifferent,
        boolean participantDifferent,
        boolean paymentMethodDifferent
) {
}
