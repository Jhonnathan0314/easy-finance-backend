package com.easyfinance.budgets.application.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Responses of the budget period adaptation (COR-04B). */
public final class BudgetPeriodAdaptationResponses {

    private BudgetPeriodAdaptationResponses() {
    }

    public record AdaptationConfigView(Integer cycleStartDay, Integer effectiveYear, Integer effectiveMonth) {
    }

    public record AdaptationBlockerView(String code, String message) {
    }

    public record AdaptationCountSum(Long count, BigDecimal sum) {
    }

    public record AdaptationItemView(
            Long budgetId,
            Integer year,
            Integer month,
            String status,
            String currentPeriodType,
            LocalDate currentStart,
            LocalDate currentEnd,
            String targetPeriodType,
            LocalDate targetStart,
            LocalDate targetEnd,
            @Schema(description = "true si el rango objetivo es de transicion (duracion distinta de la regular).") Boolean transition,
            @Schema(description = "ADAPT | NO_CHANGE | BLOCKED") String action,
            List<AdaptationBlockerView> blockers,
            Integer activeSubBudgets,
            BigDecimal plannedTotal,
            @Schema(description = "Cantidad de impactos de cuotas por estado: ACTIVE, PAID, CANCELLED.") Map<String, Integer> impactsByStatus,
            @Schema(description = "Gastos ACTIVE de la cuenta fechados en el rango ACTUAL del presupuesto (informativo).") AdaptationCountSum expensesCurrentRange,
            @Schema(description = "Gastos ACTIVE de la cuenta fechados en el rango OBJETIVO (informativo).") AdaptationCountSum expensesTargetRange
    ) {
    }

    public record AdaptationSummaryView(Integer adapt, Integer noChange, Integer blocked) {
    }

    @Schema(description = "Plan de adaptacion (solo lectura). planHash identifica el plan: cualquier cambio relevante concurrente lo invalida.")
    public record AdaptationPlanView(
            Long accountId,
            LocalDate businessDate,
            List<AdaptationConfigView> configs,
            String planHash,
            List<AdaptationItemView> items,
            AdaptationSummaryView summary
    ) {
    }

    public record AdaptationRangeView(String type, LocalDate start, LocalDate end) {
    }

    public record AdaptedItemView(Long budgetId, Integer year, Integer month, AdaptationRangeView from, AdaptationRangeView to) {
    }

    @Schema(description = "Resultado de aplicar. status: APPLIED (escribio), ALREADY_APPLIED (replay idempotente, no escribio), NOTHING_TO_ADAPT (el plan vigente no tiene cambios).")
    public record AdaptationApplyView(
            String status,
            Long accountId,
            String planHash,
            Instant appliedAt,
            Integer adaptedCount,
            List<AdaptedItemView> adapted
    ) {
    }
}
