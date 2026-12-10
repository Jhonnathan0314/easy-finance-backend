package com.easyfinance.expenses.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record ExpenseResponse(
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
        String reconciliationDifferenceTreatment,
        Instant reconciledAt,
        Long reconciledBy,
        String financialState,
        InstallmentDebtSummaryResponse installmentDebt
) {
    /** Pre-EF-04 canonical shape (financialState and installmentDebt are null: SIMPLE expenses). */
    public ExpenseResponse(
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
            String reconciliationDifferenceTreatment,
            Instant reconciledAt,
            Long reconciledBy
    ) {
        this(id, accountId, categoryId, paymentMethodId, participantId, description, amount, currency, expenseDate, paymentState, status, expenseType, sourceType, sourceDebtPaymentId, sourceDebtId, createdAt, updatedAt, reconciledDebtPaymentId, reconciliationDifferenceTreatment, reconciledAt, reconciledBy, null, null);
    }

    /** EF-04: copy carrying the derived financial state of an installment purchase. */
    public ExpenseResponse withInstallmentFinancialState(String financialState, InstallmentDebtSummaryResponse installmentDebt) {
        return new ExpenseResponse(id, accountId, categoryId, paymentMethodId, participantId, description, amount, currency, expenseDate, paymentState, status, expenseType, sourceType, sourceDebtPaymentId, sourceDebtId, createdAt, updatedAt, reconciledDebtPaymentId, reconciliationDifferenceTreatment, reconciledAt, reconciledBy, financialState, installmentDebt);
    }

    public ExpenseResponse(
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
            String reconciliationDifferenceTreatment,
            Instant reconciledAt
    ) {
        this(id, accountId, categoryId, paymentMethodId, participantId, description, amount, currency, expenseDate, paymentState, status, expenseType, sourceType, sourceDebtPaymentId, sourceDebtId, createdAt, updatedAt, reconciledDebtPaymentId, reconciliationDifferenceTreatment, reconciledAt, null);
    }

    public ExpenseResponse(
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
            Instant updatedAt
    ) {
        this(id, accountId, categoryId, paymentMethodId, participantId, description, amount, currency, expenseDate, paymentState, status, expenseType, sourceType, sourceDebtPaymentId, sourceDebtId, createdAt, updatedAt, null, null, null, null);
    }

    public ExpenseResponse(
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
            Instant createdAt,
            Instant updatedAt
    ) {
        this(id, accountId, categoryId, paymentMethodId, participantId, description, amount, currency, expenseDate, paymentState, status, expenseType, "MANUAL", null, null, createdAt, updatedAt, null, null, null, null);
    }
}
