package com.easyfinance.debts.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtPaymentReconciliationResponseDto(
        Long accountId,
        Long debtId,
        Long paymentId,
        Long expenseId,
        ReconciliationExpenseDto expense,
        BigDecimal paymentAmount,
        LocalDate paymentDate,
        ReconciliationDifferenceTreatmentDto differenceTreatment,
        Instant reconciledAt,
        Long reconciledBy,
        ReconciliationDifferencesDto differences,
        ReconciliationAmountsDto amounts
) {
}
