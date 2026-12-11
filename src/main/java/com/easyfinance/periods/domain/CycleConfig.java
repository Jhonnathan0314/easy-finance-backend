package com.easyfinance.periods.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.YearMonth;

/** A validity: from the cycle labelled {@code effective} (its first cycle) onwards the cycle starts on {@code cycleStartDay} (1 = calendar month). */
public record CycleConfig(YearMonth effective, int cycleStartDay) {

    public static final int MIN_DAY = 1;
    public static final int MAX_DAY = 28;

    public CycleConfig {
        if (effective == null) {
            throw new BusinessRuleViolationException("PERIOD_CONFIG_INVALID_PERIOD", "Effective period is required.");
        }
        requireDay(cycleStartDay);
    }

    public static int requireDay(int day) {
        if (day < MIN_DAY || day > MAX_DAY) {
            throw new BusinessRuleViolationException("PERIOD_CONFIG_INVALID_DAY", "Cycle start day must be between 1 and 28.");
        }
        return day;
    }
}
