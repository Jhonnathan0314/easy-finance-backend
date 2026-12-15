package com.easyfinance.periods.application.response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class PeriodResponses {

    private PeriodResponses() {
    }

    /** A resolved period. {@code periodType} is the type of THIS period: an account without cycles resolves FINANCIAL_CYCLE queries to CALENDAR_MONTH ranges. */
    public record PeriodView(Integer year, Integer month, LocalDate start, LocalDate end, Integer days, String periodType, Boolean transition) {
    }

    public record ConfigItem(Long id, Integer cycleStartDay, Integer effectiveYear, Integer effectiveMonth, Instant createdAt) {
    }

    /**
     * {@code configs}: validities already in force (history, ascending). {@code pendingConfig}: the scheduled validity not started yet, or null
     * (at most one). {@code currentPeriod} is resolved with ALL validities, so it already reflects a pending transition.
     */
    public record PeriodConfigView(Long accountId, String mode, LocalDate businessDate, PeriodView currentPeriod, List<ConfigItem> configs, ConfigItem pendingConfig) {
    }

    /** CICLOS-01 F2: a budget whose period snapshot (type, start, end) changes; the label and the plan (planned amounts) never change. */
    public record BudgetWindowChange(Long budgetId, Integer year, Integer month, String fromType, LocalDate fromStart, LocalDate fromEnd, String toType, LocalDate toStart, LocalDate toEnd) {
    }

    /** An installment impact re-anchored from the immutable calendar of its debt. {@code reason}: COHERENCE (its current budget did not contain the installment date) or REANCHORED. */
    public record ImpactMoveView(Long impactId, Long debtId, String status, Integer fromYear, Integer fromMonth, Long fromBudgetId, Integer toYear, Integer toMonth,
                                 boolean targetBudgetExists, LocalDate installmentDate, String reason) {
    }

    public record ExecutionByLabel(Integer year, Integer month, java.math.BigDecimal executedBefore, java.math.BigDecimal executedAfter) {
    }

    public record UniformBlocker(String code, String message) {
    }

    /** Read-only preview of {@code applyUniform}; {@code previewHash} must be echoed back to apply (any change of the account state in between makes it stale: 409). */
    public record UniformPreviewView(Long accountId, Integer currentDay, boolean uniform, Integer targetDay, boolean alreadyApplied, List<BudgetWindowChange> budgetChanges,
                                     List<ImpactMoveView> impactMoves, int normalizedImpacts, List<String> budgetsToCreate, List<ExecutionByLabel> executionByLabel,
                                     long explicitIncomeAssignments, long cycleOccurrencesToRegenerate, long staleBudgetAlertsToRemove, List<UniformBlocker> blockers, String previewHash,
                                     boolean applyEnabled) {
    }
}
