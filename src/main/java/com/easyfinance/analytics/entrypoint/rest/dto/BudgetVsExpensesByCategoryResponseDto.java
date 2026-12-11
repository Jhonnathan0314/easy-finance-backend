package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record BudgetVsExpensesByCategoryResponseDto(
        Long accountId,
        Integer year,
        Integer month,
        LocalDate from,
        LocalDate to,
        List<BudgetVsExpensesCategoryItemDto> items,
        @Schema(description = "Tipo del snapshot del presupuesto (CALENDAR_MONTH/FINANCIAL_CYCLE); sin presupuesto, el modo solicitado.")
        String periodType,
        @Schema(description = "Igual que from: inicio (inclusivo) del snapshot.")
        LocalDate periodStart,
        @Schema(description = "Igual que to: fin (inclusivo) del snapshot.")
        LocalDate periodEnd
) {
}
