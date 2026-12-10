package com.easyfinance.debts.application.response;

import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtPaymentReconciliationResponse(
        Long accountId,
        Long debtId,
        Long paymentId,
        Long expenseId,
        ExpenseResponse expense,
        BigDecimal paymentAmount,
        LocalDate paymentDate,
        String differenceTreatment,
        Instant reconciledAt,
        Long reconciledBy,
        ReconciliationDifferencesResponse differences,
        ReconciliationAmountsResponse amounts
) {
}
