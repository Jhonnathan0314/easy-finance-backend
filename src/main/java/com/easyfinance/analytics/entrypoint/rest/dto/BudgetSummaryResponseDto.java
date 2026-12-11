package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BudgetSummaryResponseDto(
        Long accountId,
        Integer year,
        Integer month,
        Long budgetId,
        BigDecimal expectedAmount,
        BigDecimal paidAmount,
        BigDecimal pendingAmount,
        Long impactsCount,
        Long paidImpactsCount,
        Long activeImpactsCount,
        Long subBudgetsCount,
        @Schema(description = "Tipo del snapshot del presupuesto (CALENDAR_MONTH/FINANCIAL_CYCLE); sin presupuesto, el modo solicitado.")
        String periodType,
        @Schema(description = "Inicio (inclusivo) del snapshot del presupuesto con el que se calcula la ejecucion.")
        LocalDate periodStart,
        @Schema(description = "Fin (inclusivo) del snapshot del presupuesto con el que se calcula la ejecucion.")
        LocalDate periodEnd
) {
}
