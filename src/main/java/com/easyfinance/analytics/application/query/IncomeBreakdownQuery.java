package com.easyfinance.analytics.application.query;

import com.easyfinance.income.domain.model.IncomeStatus;

import com.easyfinance.income.application.query.IncomeBasis;

import java.time.LocalDate;

public record IncomeBreakdownQuery(
        Long accountId,
        LocalDate from,
        LocalDate to,
        Long categoryId,
        Long participantId,
        IncomeStatus status,
        CategoryAggregationLevel aggregationLevel,
        IncomeBasis incomeBasis
) {
    /** Internal callers (financial report, tests) keep the historical meaning: income by received date. */
    public IncomeBreakdownQuery(Long accountId, LocalDate from, LocalDate to, Long categoryId, Long participantId, IncomeStatus status) {
        this(accountId, from, to, categoryId, participantId, status, CategoryAggregationLevel.LEAF, IncomeBasis.RECEIVED);
    }

    public IncomeBreakdownQuery(Long accountId, LocalDate from, LocalDate to, Long categoryId, Long participantId, IncomeStatus status,
                                CategoryAggregationLevel aggregationLevel) {
        this(accountId, from, to, categoryId, participantId, status, aggregationLevel, IncomeBasis.RECEIVED);
    }

    /** CICLOS-01 F4: a missing basis (the REST default) means ASSIGNED. */
    public IncomeBreakdownQuery {
        AnalyticsRangeValidator.validate(from, to);
        incomeBasis = incomeBasis == null ? IncomeBasis.ASSIGNED : incomeBasis;
    }
}
