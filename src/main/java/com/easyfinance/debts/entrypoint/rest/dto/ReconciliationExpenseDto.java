package com.easyfinance.debts.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record ReconciliationExpenseDto(
        Long id,
        Long accountId,
        Long categoryId,
        Long paymentMethodId,
        Long participantId,
        String description,
        BigDecimal amount,
        String currency,
        LocalDate expenseDate,
        String paymentState,
        String status,
        String expenseType,
        String sourceType,
        Long sourceDebtPaymentId,
        Long sourceDebtId,
        Instant createdAt,
        Instant updatedAt,
        Long reconciledDebtPaymentId,
        ReconciliationDifferenceTreatmentDto reconciliationDifferenceTreatment,
        Instant reconciledAt,
        Long reconciledBy
) {
}
