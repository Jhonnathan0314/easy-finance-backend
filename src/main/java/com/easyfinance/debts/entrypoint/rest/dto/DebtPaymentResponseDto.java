package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtPaymentResponseDto(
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
        @Schema(description = "How the payment counts in cash analytics.", allowableValues = {"CASH_OUTFLOW", "ALREADY_WITHHELD"}, example = "CASH_OUTFLOW")
        String cashflowTreatment,
        @Schema(description = "Id of the existing expense reconciled with this payment (EF-03), or null.", nullable = true)
        Long reconciledExpenseId,
        @Schema(description = "Derived: INTEREST_ONLY (capital 0), CAPITAL_ONLY (interest 0) or MIXED.", allowableValues = {"INTEREST_ONLY", "CAPITAL_ONLY", "MIXED"})
        String paymentKind
) {
    public DebtPaymentResponseDto {
        if (paymentKind == null) {
            paymentKind = capitalAmount != null && capitalAmount.signum() == 0 ? "INTEREST_ONLY"
                    : interestAmount != null && interestAmount.signum() == 0 ? "CAPITAL_ONLY" : "MIXED";
        }
    }

    public DebtPaymentResponseDto(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment, Long reconciledExpenseId
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, reconciledExpenseId, null);
    }

    public DebtPaymentResponseDto(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense,
            String cashflowTreatment
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, cashflowTreatment, null, null);
    }

    public DebtPaymentResponseDto(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt, boolean hasAssociatedExpense
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, hasAssociatedExpense, "CASH_OUTFLOW", null, null);
    }

    public DebtPaymentResponseDto(
            Long id, Long accountId, Long debtId, Long participantId, String paymentType, BigDecimal amount,
            BigDecimal capitalAmount, BigDecimal interestAmount, String currency, LocalDate paymentDate,
            String notes, String status, Instant createdAt, Instant updatedAt
    ) {
        this(id, accountId, debtId, participantId, paymentType, amount, capitalAmount, interestAmount, currency, paymentDate, notes, status, createdAt, updatedAt, false, "CASH_OUTFLOW", null, null);
    }
}
