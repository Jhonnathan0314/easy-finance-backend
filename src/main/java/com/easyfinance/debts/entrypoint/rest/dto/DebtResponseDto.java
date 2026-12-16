package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record DebtResponseDto(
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
        @Schema(allowableValues = {"STANDARD", "INTEREST_ONLY"}, example = "STANDARD")
        String repaymentMode,
        @Schema(description = "Periodic interest rate as a fraction (1 % = 0.010000). Only INTEREST_ONLY.", nullable = true)
        BigDecimal periodicInterestRate,
        @Schema(allowableValues = {"MONTHLY"}, nullable = true)
        String interestPeriod,
        @Schema(description = "Optional original date of the loan, may be unknown.", nullable = true)
        LocalDate originatedOn,
        @Schema(description = "Whether future manual debt planning is included in budgets.")
        boolean includeInBudget,
        @Schema(description = "Selected budget category for generated debt planning.", nullable = true)
        Long budgetCategoryId,
        @Schema(description = "Null for STANDARD.", nullable = true)
        DebtInterestDto interest,
        @Schema(description = "Null for STANDARD.", nullable = true)
        DebtCapitalDto capital
) {
    public DebtResponseDto(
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
}
