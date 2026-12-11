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
}
