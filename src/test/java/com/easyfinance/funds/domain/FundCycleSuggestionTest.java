package com.easyfinance.funds.domain;

import com.easyfinance.funds.domain.FundMath.Suggestion;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.ResolvedPeriod;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Suggested contribution over the REAL EF-07 operative resolver: calendar until 2026-12, cycle 15-14 from the 2027-01 validity (transition 2026-12 = 12-01..12-14). */
class FundCycleSuggestionTest {

    private static final PeriodResolver CALENDAR = PeriodResolver.operative(List.of());
    private static final PeriodResolver CYCLE_15 = PeriodResolver.operative(List.of(new CycleConfig(YearMonth.of(2027, 1), 15)));
    private static final PeriodResolver FROM_NOW_15 = PeriodResolver.operative(List.of(new CycleConfig(YearMonth.of(2026, 7), 15)));

    private static LocalDate d(String v) {
        return LocalDate.parse(v);
    }

    private static Suggestion exact(PeriodResolver r, String today, String target) {
        return FundMath.suggest(new BigDecimal("1200000"), BigDecimal.ZERO, d(target), DatePrecision.EXACT, d(today), r::labelOf);
    }

    @Test
    void transitionPeriodLimitsMatchTheResolver() {
        ResolvedPeriod dec = CYCLE_15.resolve(YearMonth.of(2026, 12));
        assertThat(dec.start()).isEqualTo(d("2026-12-01"));
        assertThat(dec.end()).isEqualTo(d("2026-12-14"));
        assertThat(dec.transition()).isTrue();
        ResolvedPeriod jan = CYCLE_15.resolve(YearMonth.of(2027, 1));
        assertThat(jan.start()).isEqualTo(d("2026-12-15"));
        assertThat(jan.end()).isEqualTo(d("2027-01-14"));
        assertThat(CYCLE_15.labelOf(d("2026-12-14"))).isEqualTo(YearMonth.of(2026, 12));
        assertThat(CYCLE_15.labelOf(d("2026-12-15"))).isEqualTo(YearMonth.of(2027, 1));
    }

    @Test
    void calendarAccountCountsCalendarMonths() {
        Suggestion s = exact(CALENDAR, "2026-12-12", "2027-02-15");           // 2026-12, 2027-01, 2027-02
        assertThat(s.remainingCycles()).isEqualTo(3);
        assertThat(s.perCycle()).isEqualByComparingTo("400000");
    }

    @Test
    void transitionCycleIsNeitherCountedTwiceNorSkipped() {
        // today inside the (short) December transition period (label 2026-12): 12, 01, 02 -> target 02-14 closes label 2027-02
        assertThat(exact(CYCLE_15, "2026-12-14", "2027-02-14").remainingCycles()).isEqualTo(3);
        // the day after, the current cycle is 2027-01: one period less, the transition one is not counted again
        assertThat(exact(CYCLE_15, "2026-12-15", "2027-02-14").remainingCycles()).isEqualTo(2);
        // target on the cycle limit: 02-14 belongs to 2027-02, 02-15 already to 2027-03 (cycle 15-14 vs the calendar month of the date)
        assertThat(exact(CYCLE_15, "2026-12-12", "2027-02-14").remainingCycles()).isEqualTo(3);
        assertThat(exact(CYCLE_15, "2026-12-12", "2027-02-15").remainingCycles()).isEqualTo(4);
        assertThat(exact(CALENDAR, "2026-12-12", "2027-02-15").remainingCycles()).isEqualTo(3);
        // start of the transition month
        assertThat(exact(CYCLE_15, "2026-12-01", "2026-12-14").remainingCycles()).isEqualTo(1);
        assertThat(exact(CYCLE_15, "2026-12-01", "2026-12-15").remainingCycles()).isEqualTo(2);
    }

    @Test
    void cycleStartingOnDay15AfterTheValidityIsInForce() {
        assertThat(exact(CYCLE_15, "2027-01-14", "2027-03-14").remainingCycles()).isEqualTo(3);   // 2027-01 (until 01-14), 02, 03
        assertThat(exact(CYCLE_15, "2027-01-15", "2027-03-14").remainingCycles()).isEqualTo(2);   // 2027-02, 03
        assertThat(exact(CYCLE_15, "2027-01-15", "2027-03-15").remainingCycles()).isEqualTo(3);   // 03-15 opens 2027-04
        assertThat(exact(FROM_NOW_15, "2026-12-12", "2027-03-14").remainingCycles()).isEqualTo(4);
        Suggestion overdue = exact(CYCLE_15, "2027-01-15", "2027-01-14");
        assertThat(overdue.status()).isEqualTo("OVERDUE");
    }

    @Test
    void monthPrecisionGivesARangeBetweenTheFirstAndLastDayOfTheMonth() {
        Suggestion s = FundMath.suggest(new BigDecimal("1200000"), BigDecimal.ZERO, d("2027-02-10"), DatePrecision.MONTH, d("2026-12-14"), CYCLE_15::labelOf);
        // 02-01 -> label 2027-02 (3 cycles from 2026-12); 02-28 -> label 2027-03 (4 cycles)
        assertThat(s.remainingCycles()).isEqualTo(3);
        assertThat(s.remainingCyclesMax()).isEqualTo(4);
        assertThat(s.approximate()).isTrue();
        assertThat(s.perCycle()).isEqualByComparingTo("400000");
        assertThat(s.rangeMin()).isEqualByComparingTo("300000");
        assertThat(s.rangeMax()).isEqualByComparingTo("400000");
        Suggestion calendar = FundMath.suggest(new BigDecimal("1200000"), BigDecimal.ZERO, d("2027-02-10"), DatePrecision.MONTH, d("2026-12-14"), CALENDAR::labelOf);
        assertThat(calendar.remainingCycles()).isEqualTo(3);
        assertThat(calendar.remainingCyclesMax()).isEqualTo(3);
    }
}
