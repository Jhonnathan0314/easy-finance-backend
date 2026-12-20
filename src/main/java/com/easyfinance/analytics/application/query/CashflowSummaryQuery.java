package com.easyfinance.analytics.application.query;

import com.easyfinance.income.application.query.IncomeBasis;

import java.time.LocalDate;

/** {@code incomeBasis}: null means ASSIGNED (income of the financial period); RECEIVED keeps income by received date (real cash). */
public record CashflowSummaryQuery(
        Long accountId,
        LocalDate from,
        LocalDate to,
        Long participantId,
        Long categoryId,
        Long paymentMethodId,
        IncomeBasis incomeBasis
) {
    public CashflowSummaryQuery {
        AnalyticsRangeValidator.validate(from, to);
        incomeBasis = incomeBasis == null ? IncomeBasis.ASSIGNED : incomeBasis;
    }

    public CashflowSummaryQuery(Long accountId, LocalDate from, LocalDate to, Long participantId, Long categoryId, Long paymentMethodId) {
        this(accountId, from, to, participantId, categoryId, paymentMethodId, null);
    }

    public boolean received() {
        return incomeBasis == IncomeBasis.RECEIVED;
    }
}
