package com.easyfinance.income.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record IncomeResponse(
        Long id,
        Long accountId,
        Long categoryId,
        Long participantId,
        String description,
        BigDecimal amount,
        String currency,
        LocalDate incomeDate,
        String status,
        Instant createdAt,
        Instant updatedAt,
        Long financialAccountId,
        PeriodView financialPeriod,
        SuggestedPeriod suggestedPeriod
) {

    public IncomeResponse(Long id, Long accountId, Long categoryId, Long participantId, String description, BigDecimal amount, String currency, LocalDate incomeDate, String status, Instant createdAt, Instant updatedAt) {
        this(id, accountId, categoryId, participantId, description, amount, currency, incomeDate, status, createdAt, updatedAt, null, null, null);
    }

    public IncomeResponse(Long id, Long accountId, Long categoryId, Long participantId, String description, BigDecimal amount, String currency, LocalDate incomeDate, String status, Instant createdAt, Instant updatedAt, Long financialAccountId) {
        this(id, accountId, categoryId, participantId, description, amount, currency, incomeDate, status, createdAt, updatedAt, financialAccountId, null, null);
    }

    /** Effective financial period of the income and its date window under the account's configuration. {@code source}: AUTO | EXPLICIT. */
    public record PeriodView(int year, int month, String source, LocalDate windowStart, LocalDate windowEnd) {
    }

    /** The automatic period of the received date (what the income follows when nothing is assigned). */
    public record SuggestedPeriod(int year, int month) {
    }
}
