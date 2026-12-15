package com.easyfinance.analytics.application.response;

import java.time.LocalDate;
import java.util.List;

/** {@code incomeBasis} and {@code incomeBridge} only accompany income breakdowns (null for expenses). */
public record CategoryBreakdownResponse(
        Long accountId,
        LocalDate from,
        LocalDate to,
        List<CategoryAmountItem> items,
        String incomeBasis,
        IncomeBridge incomeBridge
) {
    public CategoryBreakdownResponse(Long accountId, LocalDate from, LocalDate to, List<CategoryAmountItem> items) {
        this(accountId, from, to, items, null, null);
    }
}
