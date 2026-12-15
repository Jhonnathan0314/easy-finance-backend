package com.easyfinance.income.application.command;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.YearMonth;

/** CICLOS-01 F1: how an income's financial period is chosen. AUTO clears the explicit assignment (the period follows the date and the configuration). */
public record FinancialPeriodChoice(boolean auto, YearMonth period) {

    public static final FinancialPeriodChoice AUTO = new FinancialPeriodChoice(true, null);

    public FinancialPeriodChoice {
        if (auto && period != null) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "An automatic period cannot carry a year and month.");
        }
        if (!auto && period == null) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "An explicit period requires year and month.");
        }
        if (period != null && (period.getYear() < 2000 || period.getYear() > 2100)) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "Income financial period year is invalid.");
        }
    }

    public static FinancialPeriodChoice explicit(int year, int month) {
        if (year < 2000 || year > 2100 || month < 1 || month > 12) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "Income financial period is invalid.");
        }
        return new FinancialPeriodChoice(false, YearMonth.of(year, month));
    }

    /** The period to store: {@code null} for automatic. */
    public YearMonth stored() {
        return auto ? null : period;
    }
}
