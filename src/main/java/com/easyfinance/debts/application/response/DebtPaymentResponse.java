package com.easyfinance.debts.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtPaymentResponse(
        Long id,
        Long accountId,
        Long debtId,
        Long participantId,
        String paymentType,
        BigDecimal amount,
        BigDecimal capitalAmount,
        BigDecimal interestAmount,
        String currency,
        LocalDate paymentDate,
        String notes,
        String status,
        Instant createdAt,
        Instant updatedAt,
        boolean hasAssociatedExpense,
        String cashflowTreatment,
        Long reconciledExpenseId
) {
    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, "CASH_OUTFLOW", null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, false, "CASH_OUTFLOW", null);
    }
}
