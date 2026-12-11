package com.easyfinance.periods.domain;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;

/** A labelled period: {@code label} = month of closing, {@code start} inclusive, {@code end} inclusive. */
public record ResolvedPeriod(YearMonth label, LocalDate start, LocalDate end, PeriodType type, boolean transition) {

    public int days() {
        return (int) (ChronoUnit.DAYS.between(start, end) + 1);
    }

    public boolean contains(LocalDate date) {
        return !date.isBefore(start) && !date.isAfter(end);
    }

    public boolean sameRange(LocalDate otherStart, LocalDate otherEnd) {
        return start.equals(otherStart) && end.equals(otherEnd);
    }
}
