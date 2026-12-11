package com.easyfinance.budgets.application.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Read-only proposal (EF-07): what would change for the existing budgets if the validity were applied. Nothing is written. */
public record CycleAdaptationProposalResponse(
        Long accountId,
        Integer cycleStartDay,
        Integer effectiveYear,
        Integer effectiveMonth,
        List<Item> items
) {
    public record Item(
            Long budgetId,
            Integer year,
            Integer month,
            String status,
            String currentPeriodType,
            LocalDate currentStart,
            LocalDate currentEnd,
            String proposedPeriodType,
            LocalDate proposedStart,
            LocalDate proposedEnd,
            @Schema(description = "true si el ciclo propuesto es de transicion (duracion distinta de la regular).") Boolean transition,
            Boolean hasExecution,
            Boolean hasManualSubBudgets,
            BigDecimal plannedTotal,
            @Schema(description = "REPLACE_EMPTY | REVIEW_WITH_PLAN | TRANSITION_SHORT_MANUAL | NO_CHANGE (el rango propuesto ya es el actual).") String suggestedAction,
            List<Conflict> conflicts
    ) {
    }

    @Schema(description = "Conflicto del rango propuesto con un presupuesto que NO se adaptaria (code BUDGET_PERIOD_OVERLAP).")
    public record Conflict(String code, Integer year, Integer month, Long budgetId) {
    }
}
