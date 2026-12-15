package com.easyfinance.analytics.application.query;

import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

/**
 * {@code periodType} null means CALENDAR_MONTH (the historical behaviour). {@code cycleStartDay} is only valid, and required, with RETROSPECTIVE_CYCLE.
 * Budget analytics ignore both for an existing budget: they always use the budget's own snapshot.
 */
public record MonthlyAnalyticsQuery(Long accountId, Integer year, Integer month, PeriodType periodType, Integer cycleStartDay, com.easyfinance.income.application.query.IncomeBasis incomeBasis) {
    public MonthlyAnalyticsQuery {
        if (year == null || year < 2000 || year > 2100 || month == null || month < 1 || month > 12) {
            throw new BusinessRuleViolationException("ANALYTICS_PERIOD_INVALID", "Analytics period is invalid.");
        }
    }

    public MonthlyAnalyticsQuery(Long accountId, Integer year, Integer month) {
        this(accountId, year, month, null, null, null);
    }

    public MonthlyAnalyticsQuery(Long accountId, Integer year, Integer month, PeriodType periodType, Integer cycleStartDay) {
        this(accountId, year, month, periodType, cycleStartDay, null);
    }

    public boolean received() {
        return incomeBasis == com.easyfinance.income.application.query.IncomeBasis.RECEIVED;
    }

    public PeriodType effectivePeriodType() {
        return periodType == null ? PeriodType.CALENDAR_MONTH : periodType;
    }
}
