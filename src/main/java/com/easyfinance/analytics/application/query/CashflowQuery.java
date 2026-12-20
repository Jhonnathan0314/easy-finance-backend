package com.easyfinance.analytics.application.query;

import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;

/**
 * {@code periodType/cycleStartDay/incomeBasis} only apply to groupBy=CYCLE (default there: the account's operative FINANCIAL_CYCLE, income ASSIGNED = by effective period).
 * DAY/WEEK/MONTH are calendar cuts of real cash: income stays by received date (RECEIVED).
 */
public record CashflowQuery(
        Long accountId,
        LocalDate from,
        LocalDate to,
        CashflowGroupBy groupBy,
        Long participantId,
        PeriodType periodType,
        Integer cycleStartDay,
        com.easyfinance.income.application.query.IncomeBasis incomeBasis
) {
    public CashflowQuery {
        AnalyticsRangeValidator.validate(from, to);
        if (groupBy == null) {
            throw new BusinessRuleViolationException("ANALYTICS_GROUP_BY_INVALID", "Analytics groupBy is invalid.");
        }
    }

    public CashflowQuery(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, Long participantId) {
        this(accountId, from, to, groupBy, participantId, null, null, null);
    }

    public CashflowQuery(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, Long participantId, PeriodType periodType, Integer cycleStartDay) {
        this(accountId, from, to, groupBy, participantId, periodType, cycleStartDay, null);
    }
}
