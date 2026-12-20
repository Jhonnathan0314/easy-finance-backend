package com.easyfinance.analytics.application.response;

import com.easyfinance.analytics.application.query.CashflowGroupBy;

import java.time.LocalDate;
import java.util.List;

/** {@code periodType}: only for groupBy=CYCLE, the mode used to cut cycles (CALENDAR_MONTH otherwise). */
public record CashflowResponse(
        Long accountId,
        LocalDate from,
        LocalDate to,
        CashflowGroupBy groupBy,
        List<CashflowItem> items,
        String periodType,
        String incomeBasis
) {
    public CashflowResponse(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, List<CashflowItem> items) {
        this(accountId, from, to, groupBy, items, null, "RECEIVED");
    }

    public CashflowResponse(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, List<CashflowItem> items, String periodType) {
        this(accountId, from, to, groupBy, items, periodType, "RECEIVED");
    }
}
