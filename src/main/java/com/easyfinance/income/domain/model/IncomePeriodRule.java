package com.easyfinance.income.domain.model;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * THE rule of the automatic financial period of an income (not to be confused with the cycle window that contains a date, which is
 * {@code PeriodResolver} and is used by every other module): an income belongs to the month AFTER the calendar month it is received in,
 * whatever the day (received in October on the 1st, 14th, 15th or 31st -> November; December -> January of the next year).
 * The effective period is the explicit assignment when there is one, otherwise this rule. The received date is never altered.
 * The SQL twin is {@code date_trunc('month', income_date) + interval '1 month'} (kept equivalent by an integration test).
 */
public final class IncomePeriodRule {

    private IncomePeriodRule() {
    }

    public static YearMonth automaticLabel(LocalDate receivedDate) {
        return YearMonth.from(receivedDate).plusMonths(1);
    }

    public static YearMonth effectiveLabel(YearMonth assigned, LocalDate receivedDate) {
        return assigned != null ? assigned : automaticLabel(receivedDate);
    }

    /** Calendar month of reception of the incomes whose AUTOMATIC period is {@code label}. */
    public static YearMonth receptionMonthOf(YearMonth label) {
        return label.minusMonths(1);
    }
}
