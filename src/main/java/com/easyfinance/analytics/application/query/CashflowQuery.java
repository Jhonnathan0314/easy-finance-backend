package com.easyfinance.analytics.application.query;

import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;

/** {@code periodType/cycleStartDay} only apply to groupBy=CYCLE (default there: the account's operative FINANCIAL_CYCLE). */
public record CashflowQuery(
        Long accountId,
        LocalDate from,
        LocalDate to,
        CashflowGroupBy groupBy,
        Long participantId,
        PeriodType periodType,
        Integer cycleStartDay
) {
    public CashflowQuery {
        AnalyticsRangeValidator.validate(from, to);
        if (groupBy == null) {
            throw new BusinessRuleViolationException("ANALYTICS_GROUP_BY_INVALID", "Analytics groupBy is invalid.");
        }
    }

    public CashflowQuery(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, Long participantId) {
        this(accountId, from, to, groupBy, participantId, null, null);
    }
}
