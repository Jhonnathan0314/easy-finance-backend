package com.easyfinance.periods.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/** Pure rules about validities relative to the business day. */
public final class PeriodConfigRules {

    public static final int MIN_YEAR = 2000;
    public static final int MAX_YEAR = 2100;

    private PeriodConfigRules() {
    }

    public static YearMonth requireLabel(Integer year, Integer month, String code) {
        if (year == null || month == null || year < MIN_YEAR || year > MAX_YEAR || month < 1 || month > 12) {
            throw new BusinessRuleViolationException(code, "Period year/month is invalid.");
        }
        return YearMonth.of(year, month);
    }

    /** First day covered by the validity: the day its first cycle opens. */
    public static LocalDate firstDay(CycleConfig config) {
        return config.cycleStartDay() == 1 ? config.effective().atDay(1) : config.effective().minusMonths(1).atDay(config.cycleStartDay());
    }

    /** A validity is pending (not started) while the business day has not reached the first day of its first cycle. Started validities are immutable. */
    public static boolean isPending(CycleConfig config, LocalDate today) {
        return firstDay(config).isAfter(today);
    }

    public static List<CycleConfig> started(List<CycleConfig> all, LocalDate today) {
        return all.stream().filter(c -> !isPending(c, today)).toList();
    }

    public static List<CycleConfig> pending(List<CycleConfig> all, LocalDate today) {
        return all.stream().filter(c -> isPending(c, today)).toList();
    }
}
