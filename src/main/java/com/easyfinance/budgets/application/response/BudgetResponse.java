package com.easyfinance.budgets.application.response;

import java.time.Instant;
import java.time.LocalDate;

/** {@code (year, month)} is the LABEL (month of closing); {@code periodType/periodStart/periodEnd} is the immutable snapshot used to execute the budget. */
public record BudgetResponse(
        Long id,
        Long accountId,
        Integer year,
        Integer month,
        String name,
        String status,
        String periodType,
        LocalDate periodStart,
        LocalDate periodEnd,
        Boolean transition,
        Instant createdAt,
        Instant updatedAt
) {
    public BudgetResponse(Long id, Long accountId, Integer year, Integer month, String name, String status, Instant createdAt, Instant updatedAt) {
        this(id, accountId, year, month, name, status, null, null, null, null, createdAt, updatedAt);
    }
}
