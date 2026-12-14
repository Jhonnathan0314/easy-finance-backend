package com.easyfinance.budgets.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.Instant;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

public record SubBudgetResponseDto(
        Long id,
        Long accountId,
        Long budgetId,
        Long categoryId,
        CategoryBudgetScope categoryScope,
        Long participantId,
        Long debtId,
        String name,
        BigDecimal plannedAmount,
        String plannedCurrency,
        BigDecimal spentAmount,
        String spentCurrency,
        String status,
        String sourceType,
        Instant createdAt,
        Instant updatedAt
) {
    public SubBudgetResponseDto(Long id, Long accountId, Long budgetId, Long categoryId, Long participantId, Long debtId, String name, BigDecimal plannedAmount, String plannedCurrency, BigDecimal spentAmount, String spentCurrency, String status, String sourceType, Instant createdAt, Instant updatedAt) {
        this(id, accountId, budgetId, categoryId, CategoryBudgetScope.EXACT, participantId, debtId, name, plannedAmount, plannedCurrency, spentAmount, spentCurrency, status, sourceType, createdAt, updatedAt);
    }
}
