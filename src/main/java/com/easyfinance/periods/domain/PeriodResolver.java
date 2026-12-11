package com.easyfinance.periods.domain;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure period resolution (no clock, no I/O). With {@code S(L)} the start day in force for label {@code L=(Y,M)} (1 when no validity applies):
 * <pre>
 *   start(L) = S(L)==1 ? (Y,M,1) : (Y,M-1,S(L))          (start inclusive: day S opens the cycle, day S-1 closes the previous one)
 *   end(L)   = start(L+1) - 1 day                         (L+1 uses ITS OWN start day, so consecutive cycles are contiguous even when S changes)
 * </pre>
 * The label is the month of closing. {@link #labelOf(LocalDate)} is the exact inverse. A cycle is a transition when its length differs from
 * the regular one because the start day changes between L and L+1.
 */
public final class PeriodResolver {

    private final PeriodType mode;
    private final List<CycleConfig> configs; // ascending by effective; empty for calendar/retrospective
    private final int uniformDay;            // used when configs is empty

    private PeriodResolver(PeriodType mode, List<CycleConfig> configs, int uniformDay) {
        this.mode = mode;
        this.configs = configs;
        this.uniformDay = uniformDay;
    }

    /** Plain calendar months (S = 1). */
    public static PeriodResolver calendar() {
        return new PeriodResolver(PeriodType.CALENDAR_MONTH, List.of(), 1);
    }

    /** Read-only retrospective view: constant start day for every label. */
    public static PeriodResolver retrospective(int cycleStartDay) {
        return new PeriodResolver(PeriodType.RETROSPECTIVE_CYCLE, List.of(), CycleConfig.requireDay(cycleStartDay));
    }

    /** Operative resolver of an account: validities in force; S = 1 before the first validity. */
    public static PeriodResolver operative(List<CycleConfig> validities) {
        List<CycleConfig> sorted = new ArrayList<>(validities);
        sorted.sort(Comparator.comparing(CycleConfig::effective));
        return new PeriodResolver(PeriodType.FINANCIAL_CYCLE, List.copyOf(sorted), 1);
    }

    public PeriodType mode() {
        return mode;
    }

    public int startDay(YearMonth label) {
        if (configs.isEmpty()) {
            return uniformDay;
        }
        int day = 1;
        for (CycleConfig config : configs) {
            if (config.effective().isAfter(label)) {
                break;
            }
            day = config.cycleStartDay();
        }
        return day;
    }

    public LocalDate start(YearMonth label) {
        int day = startDay(label);
        return day == 1 ? label.atDay(1) : label.minusMonths(1).atDay(day);
    }

    public LocalDate end(YearMonth label) {
        return start(label.plusMonths(1)).minusDays(1);
    }

    public ResolvedPeriod resolve(YearMonth label) {
        int day = startDay(label);
        int nextDay = startDay(label.plusMonths(1));
        PeriodType type = switch (mode) {
            case CALENDAR_MONTH -> PeriodType.CALENDAR_MONTH;
            case RETROSPECTIVE_CYCLE -> PeriodType.RETROSPECTIVE_CYCLE;
            case FINANCIAL_CYCLE -> day == 1 && nextDay == 1 ? PeriodType.CALENDAR_MONTH : PeriodType.FINANCIAL_CYCLE;
        };
        boolean transition = mode == PeriodType.FINANCIAL_CYCLE && day != nextDay;
        return new ResolvedPeriod(label, start(label), end(label), type, transition);
    }

    /** Inverse of {@link #resolve}: the label whose range contains the date. A date of month M belongs to label M or M+1. */
    public YearMonth labelOf(LocalDate date) {
        YearMonth month = YearMonth.from(date);
        return !date.isAfter(end(month)) ? month : month.plusMonths(1);
    }

    public ResolvedPeriod resolveDate(LocalDate date) {
        return resolve(labelOf(date));
    }

    /** Consecutive periods from label {@code first} to label {@code last}, both inclusive. */
    public List<ResolvedPeriod> range(YearMonth first, YearMonth last) {
        List<ResolvedPeriod> periods = new ArrayList<>();
        for (YearMonth label = first; !label.isAfter(last); label = label.plusMonths(1)) {
            periods.add(resolve(label));
        }
        return periods;
    }

    /** The periods that cover every date of [from, to]: from the period of {@code from} to the period of {@code to}. */
    public List<ResolvedPeriod> covering(LocalDate from, LocalDate to) {
        return range(labelOf(from), labelOf(to));
    }
}
