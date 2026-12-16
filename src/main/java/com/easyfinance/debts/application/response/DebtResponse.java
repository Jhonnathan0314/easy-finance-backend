package com.easyfinance.debts.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtResponse(
        Long id,
        Long accountId,
        Long participantId,
        Long originExpenseId,
        String sourceType,
        String name,
        String description,
        BigDecimal totalAmount,
        BigDecimal scheduledTotalAmount,
        String totalCurrency,
        BigDecimal remainingAmount,
        String remainingCurrency,
        Integer installmentCount,
        BigDecimal installmentAmount,
        String installmentCurrency,
        LocalDate startDate,
        LocalDate endDate,
        String state,
        String notes,
        Instant createdAt,
        Instant updatedAt,
        String repaymentMode,
        BigDecimal periodicInterestRate,
        String interestPeriod,
        LocalDate originatedOn,
        boolean includeInBudget,
        Long budgetCategoryId,
        DebtInterestResponse interest,
        DebtCapitalResponse capital
) {
    /** Legacy shape (scheduled-installments behaviour): the new fields take their defaults. */
    public DebtResponse(
            Long id, Long accountId, Long participantId, Long originExpenseId, String sourceType, String name,
            String description, BigDecimal totalAmount, BigDecimal scheduledTotalAmount, String totalCurrency,
            BigDecimal remainingAmount, String remainingCurrency, Integer installmentCount, BigDecimal installmentAmount,
            String installmentCurrency, LocalDate startDate, LocalDate endDate, String state, String notes,
            Instant createdAt, Instant updatedAt
    ) {
        this(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount,
                totalCurrency, remainingAmount, remainingCurrency, installmentCount, installmentAmount, installmentCurrency,
                startDate, endDate, state, notes, createdAt, updatedAt, "STANDARD", null, null, null, false, null, null, null);
    }

    public DebtResponse(
            Long id, Long accountId, Long participantId, Long originExpenseId, String sourceType, String name,
            String description, BigDecimal totalAmount, BigDecimal scheduledTotalAmount, String totalCurrency,
            BigDecimal remainingAmount, String remainingCurrency, Integer installmentCount, BigDecimal installmentAmount,
            String installmentCurrency, LocalDate startDate, LocalDate endDate, String state, String notes,
            Instant createdAt, Instant updatedAt, String repaymentMode, BigDecimal periodicInterestRate,
            String interestPeriod, LocalDate originatedOn, DebtInterestResponse interest, DebtCapitalResponse capital
    ) {
        this(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount,
                totalCurrency, remainingAmount, remainingCurrency, installmentCount, installmentAmount, installmentCurrency,
                startDate, endDate, state, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate,
                interestPeriod, originatedOn, false, null, interest, capital);
    }
}
