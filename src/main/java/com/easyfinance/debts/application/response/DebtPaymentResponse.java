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
        Long reconciledExpenseId,
        String paymentKind,
        Long paymentMethodId,
        String expenseDescription
) {
    /** paymentKind is derived: INTEREST_ONLY (capital 0), CAPITAL_ONLY (interest 0), otherwise MIXED. */
    public DebtPaymentResponse {
        if (paymentKind == null) {
            paymentKind = capitalAmount != null && capitalAmount.signum() == 0 ? "INTEREST_ONLY"
                    : interestAmount != null && interestAmount.signum() == 0 ? "CAPITAL_ONLY" : "MIXED";
        }
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment, Long reconciledExpenseId, String paymentKind, Long paymentMethodId
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, reconciledExpenseId, paymentKind, paymentMethodId, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment, Long reconciledExpenseId, String paymentKind
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, reconciledExpenseId, paymentKind, null, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment, Long reconciledExpenseId
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, reconciledExpenseId, null, null, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, null, null, null, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, "CASH_OUTFLOW", null, null, null, null);
    }

    public DebtPaymentResponse(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, false, "CASH_OUTFLOW", null, null, null, null);
    }
}
