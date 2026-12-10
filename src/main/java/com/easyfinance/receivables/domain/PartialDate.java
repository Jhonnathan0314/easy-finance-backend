package com.easyfinance.receivables.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * A date known only up to a precision. The stored date is normalized: MONTH keeps the first day of the month, YEAR keeps January 1st,
 * UNKNOWN keeps no date. No part of the system may invent a month or a day that the user does not know.
 */
public record PartialDate(LocalDate date, DatePrecision precision) {

    public static final PartialDate UNKNOWN = new PartialDate(null, DatePrecision.UNKNOWN);

    public PartialDate {
        if (precision == null) {
            throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "A date precision is required.");
        }
        switch (precision) {
            case UNKNOWN -> {
                if (date != null) {
                    throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "An UNKNOWN date must not carry a date.");
                }
            }
            case EXACT -> {
                if (date == null) {
                    throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "An EXACT date requires a date.");
                }
            }
            case MONTH -> {
                if (date == null) {
                    throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "A MONTH date requires a date inside the month.");
                }
                date = date.withDayOfMonth(1);
            }
            case YEAR -> {
                if (date == null) {
                    throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "A YEAR date requires a date inside the year.");
                }
                date = LocalDate.of(date.getYear(), 1, 1);
            }
        }
    }

    /** Builds a partial date from an optional date and an optional precision (no precision means UNKNOWN when there is no date). */
    public static PartialDate of(LocalDate date, DatePrecision precision) {
        if (precision == null) {
            if (date == null) {
                return UNKNOWN;
            }
            throw new BusinessRuleViolationException("DATE_PRECISION_INVALID", "A date precision is required when a date is given.");
        }
        return new PartialDate(date, precision);
    }

    public boolean isKnown() {
        return precision != DatePrecision.UNKNOWN;
    }

    public boolean isExact() {
        return precision == DatePrecision.EXACT;
    }

    /** First instant of the period the date can denote; null when UNKNOWN. */
    public LocalDate earliest() {
        return date;
    }

    /** Last day of the period the date can denote; null when UNKNOWN. */
    public LocalDate latest() {
        return switch (precision) {
            case EXACT -> date;
            case MONTH -> YearMonth.from(date).atEndOfMonth();
            case YEAR -> LocalDate.of(date.getYear(), 12, 31);
            case UNKNOWN -> null;
        };
    }

    /** Clearly in the future (America/Bogota "today" is supplied by the caller): partial dates only when the whole period lies ahead. */
    public boolean isFuture(LocalDate today) {
        return switch (precision) {
            case EXACT -> date.isAfter(today);
            case MONTH -> YearMonth.from(date).isAfter(YearMonth.from(today));
            case YEAR -> date.getYear() > today.getYear();
            case UNKNOWN -> false;
        };
    }

    /** True when the whole period of this date lies strictly before the whole period of {@code other} (both known). */
    public boolean provablyBefore(PartialDate other) {
        return isKnown() && other.isKnown() && latest().isBefore(other.earliest());
    }
}
