package com.easyfinance.analytics.application.response;

import java.time.LocalDate;

/** The stored period snapshot of a budget (immutable). */
public record BudgetPeriodSnapshot(String periodType, LocalDate start, LocalDate end) {
}
