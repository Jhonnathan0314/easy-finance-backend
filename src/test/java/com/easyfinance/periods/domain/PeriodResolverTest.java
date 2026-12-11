package com.easyfinance.periods.domain;

import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PeriodResolverTest {

    private static YearMonth ym(int y, int m) {
        return YearMonth.of(y, m);
    }

    private static LocalDate d(int y, int m, int day) {
        return LocalDate.of(y, m, day);
    }

    private static PeriodResolver op(Object... pairs) {
        List<CycleConfig> configs = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) {
            configs.add(new CycleConfig((YearMonth) pairs[i], (Integer) pairs[i + 1]));
        }
        return PeriodResolver.operative(configs);
    }

    // ---------------------------------------------------------------- calendar and target scenario

    @Test
    void calendarMonthsAreWholeMonthsAndNeverTransitions() {
        PeriodResolver calendar = PeriodResolver.calendar();
        ResolvedPeriod feb2028 = calendar.resolve(ym(2028, 2));
        assertThat(feb2028.start()).isEqualTo(d(2028, 2, 1));
        assertThat(feb2028.end()).isEqualTo(d(2028, 2, 29));
        assertThat(feb2028.type()).isEqualTo(PeriodType.CALENDAR_MONTH);
        assertThat(feb2028.transition()).isFalse();
        assertThat(calendar.resolve(ym(2027, 2)).end()).isEqualTo(d(2027, 2, 28));
        assertThat(calendar.resolve(ym(2026, 12)).days()).isEqualTo(31);
    }

    @Test
    void operativeWithoutValiditiesBehavesAsCalendarMonths() {
        PeriodResolver none = PeriodResolver.operative(List.of());
        for (YearMonth label = ym(2024, 1); !label.isAfter(ym(2030, 12)); label = label.plusMonths(1)) {
            ResolvedPeriod p = none.resolve(label);
            assertThat(p.start()).isEqualTo(label.atDay(1));
            assertThat(p.end()).isEqualTo(label.atEndOfMonth());
            assertThat(p.type()).isEqualTo(PeriodType.CALENDAR_MONTH);
            assertThat(p.transition()).isFalse();
        }
    }

    @Test
    void targetScenarioOfAccountOne() {
        // cycleStartDay=15 effective 2027-01: 2026-12 is the short transition 1-14 Dec, then 15th to 14th
        PeriodResolver r = op(ym(2027, 1), 15);
        ResolvedPeriod dec = r.resolve(ym(2026, 12));
        assertThat(dec.start()).isEqualTo(d(2026, 12, 1));
        assertThat(dec.end()).isEqualTo(d(2026, 12, 14));
        assertThat(dec.transition()).isTrue();
        assertThat(dec.type()).isEqualTo(PeriodType.FINANCIAL_CYCLE);
        assertThat(dec.days()).isEqualTo(14);

        ResolvedPeriod jan = r.resolve(ym(2027, 1));
        assertThat(jan.start()).isEqualTo(d(2026, 12, 15));
        assertThat(jan.end()).isEqualTo(d(2027, 1, 14));
        assertThat(jan.transition()).isFalse();
        ResolvedPeriod feb = r.resolve(ym(2027, 2));
        assertThat(feb.start()).isEqualTo(d(2027, 1, 15));
        assertThat(feb.end()).isEqualTo(d(2027, 2, 14));

        // labels before the transition stay calendar months
        ResolvedPeriod nov = r.resolve(ym(2026, 11));
        assertThat(nov.start()).isEqualTo(d(2026, 11, 1));
        assertThat(nov.end()).isEqualTo(d(2026, 11, 30));
        assertThat(nov.type()).isEqualTo(PeriodType.CALENDAR_MONTH);
    }

    @Test
    void startIsInclusiveDay15OpensTheCycleAndDay14ClosesThePreviousOne() {
        PeriodResolver r = op(ym(2027, 1), 15);
        assertThat(r.labelOf(d(2027, 1, 14))).isEqualTo(ym(2027, 1));
        assertThat(r.labelOf(d(2027, 1, 15))).isEqualTo(ym(2027, 2));
        assertThat(r.labelOf(d(2026, 12, 14))).isEqualTo(ym(2026, 12));
        assertThat(r.labelOf(d(2026, 12, 15))).isEqualTo(ym(2027, 1));
        assertThat(r.labelOf(d(2026, 12, 31))).isEqualTo(ym(2027, 1));
    }

    // ---------------------------------------------------------------- February, leap year, year change

    @Test
    void februaryAndLeapYearOnlyChangeTheLengthOfTheCycleThatContainsIt() {
        PeriodResolver r = op(ym(2020, 1), 15);
        assertThat(r.resolve(ym(2027, 3)).days()).isEqualTo(28); // 02-15 .. 03-14, 2027 not leap
        assertThat(r.resolve(ym(2028, 3)).days()).isEqualTo(29); // 2028 is leap
        assertThat(r.resolve(ym(2028, 3)).start()).isEqualTo(d(2028, 2, 15));
        assertThat(r.resolve(ym(2028, 3)).end()).isEqualTo(d(2028, 3, 14));
        assertThat(r.resolve(ym(2028, 2)).start()).isEqualTo(d(2028, 1, 15));
        assertThat(r.resolve(ym(2028, 2)).end()).isEqualTo(d(2028, 2, 14));
        assertThat(r.labelOf(d(2028, 2, 29))).isEqualTo(ym(2028, 3));
        assertThat(r.labelOf(d(2027, 2, 28))).isEqualTo(ym(2027, 3));
    }

    @Test
    void day28NeverBreaksInFebruary() {
        PeriodResolver r = op(ym(2020, 1), 28);
        assertThat(r.resolve(ym(2027, 3)).start()).isEqualTo(d(2027, 2, 28));
        assertThat(r.resolve(ym(2027, 3)).end()).isEqualTo(d(2027, 3, 27));
        assertThat(r.resolve(ym(2028, 3)).start()).isEqualTo(d(2028, 2, 28));
        assertThat(r.labelOf(d(2028, 2, 29))).isEqualTo(ym(2028, 3));
        assertThat(r.labelOf(d(2028, 2, 27))).isEqualTo(ym(2028, 2));
    }

    @Test
    void yearChangeDecemberToJanuary() {
        PeriodResolver r = op(ym(2020, 1), 15);
        ResolvedPeriod jan = r.resolve(ym(2027, 1));
        assertThat(jan.start()).isEqualTo(d(2026, 12, 15));
        assertThat(jan.end()).isEqualTo(d(2027, 1, 14));
        assertThat(r.labelOf(d(2026, 12, 20))).isEqualTo(ym(2027, 1));
        assertThat(r.labelOf(d(2027, 12, 20))).isEqualTo(ym(2028, 1));
    }

    // ---------------------------------------------------------------- start day S in 1, 15, 28: ten years without gaps or overlaps, inverse = identity

    @ParameterizedTest
    @ValueSource(ints = {1, 15, 28})
    void tenYearSequenceHasNoGapsNoOverlapsAndLabelOfIsTheInverse(int day) {
        PeriodResolver r = day == 1 ? PeriodResolver.calendar() : op(ym(2019, 1), day);
        assertContiguousAndInverse(r, ym(2020, 1), ym(2029, 12));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 15, 28})
    void retrospectiveCycleUsesAUniformDayOverAnyHistoricalRange(int day) {
        PeriodResolver r = PeriodResolver.retrospective(day);
        assertContiguousAndInverse(r, ym(2020, 1), ym(2029, 12));
        ResolvedPeriod p = r.resolve(ym(2022, 5));
        assertThat(p.type()).isEqualTo(PeriodType.RETROSPECTIVE_CYCLE);
        assertThat(p.transition()).isFalse();
        assertThat(p.start()).isEqualTo(day == 1 ? d(2022, 5, 1) : d(2022, 4, day));
    }

    @Test
    void retrospectiveIgnoresValiditiesBecauseItIsAnotherResolver() {
        PeriodResolver retro = PeriodResolver.retrospective(15);
        assertThat(retro.resolve(ym(2026, 12)).start()).isEqualTo(d(2026, 11, 15));
        assertThat(retro.resolve(ym(2026, 12)).end()).isEqualTo(d(2026, 12, 14));
        assertThat(retro.resolve(ym(2026, 12)).days()).isEqualTo(30);
        assertThat(retro.resolve(ym(2021, 7)).start()).isEqualTo(d(2021, 6, 15));
    }

    // ---------------------------------------------------------------- intermediate changes of S: short and long transitions

    @Test
    void changesOfStartDayCreateShortAndLongTransitionsWithoutGaps() {
        // 1 -> 15 (short: 1-14), 15 -> 20 (long), 20 -> 1 (long, back to calendar), 1 -> 28 (short)
        PeriodResolver r = op(ym(2027, 1), 15, ym(2027, 6), 20, ym(2028, 1), 1, ym(2028, 6), 28);
        assertContiguousAndInverse(r, ym(2026, 1), ym(2030, 12));

        ResolvedPeriod short1 = r.resolve(ym(2026, 12));
        assertThat(short1.days()).isEqualTo(14);
        assertThat(short1.transition()).isTrue();

        ResolvedPeriod long1 = r.resolve(ym(2027, 5)); // S=15, next S=20: 04-15 .. 05-19
        assertThat(long1.start()).isEqualTo(d(2027, 4, 15));
        assertThat(long1.end()).isEqualTo(d(2027, 5, 19));
        assertThat(long1.days()).isEqualTo(35);
        assertThat(long1.transition()).isTrue();

        ResolvedPeriod regular = r.resolve(ym(2027, 7)); // S=20 both sides
        assertThat(regular.start()).isEqualTo(d(2027, 6, 20));
        assertThat(regular.end()).isEqualTo(d(2027, 7, 19));
        assertThat(regular.transition()).isFalse();

        ResolvedPeriod backToCalendar = r.resolve(ym(2027, 12)); // S=20, next S=1: 11-20 .. 12-31 (long)
        assertThat(backToCalendar.start()).isEqualTo(d(2027, 11, 20));
        assertThat(backToCalendar.end()).isEqualTo(d(2027, 12, 31));
        assertThat(backToCalendar.transition()).isTrue();

        ResolvedPeriod calendarAgain = r.resolve(ym(2028, 3));
        assertThat(calendarAgain.type()).isEqualTo(PeriodType.CALENDAR_MONTH);
        assertThat(calendarAgain.days()).isEqualTo(31);

        ResolvedPeriod toDay28 = r.resolve(ym(2028, 5)); // S=1, next S=28: 05-01 .. 05-27 (short)
        assertThat(toDay28.end()).isEqualTo(d(2028, 5, 27));
        assertThat(toDay28.transition()).isTrue();
        assertThat(r.resolve(ym(2028, 7)).start()).isEqualTo(d(2028, 6, 28));
    }

    @Test
    void randomValiditySetsAlwaysProduceContiguousCyclesAndExactInverse() {
        Random random = new Random(20261210L);
        for (int round = 0; round < 200; round++) {
            List<CycleConfig> configs = new ArrayList<>();
            YearMonth label = ym(2025, 1).plusMonths(random.nextInt(6));
            int changes = random.nextInt(6);
            for (int i = 0; i < changes; i++) {
                configs.add(new CycleConfig(label, 1 + random.nextInt(28)));
                label = label.plusMonths(1 + random.nextInt(9));
            }
            assertContiguousAndInverse(PeriodResolver.operative(configs), ym(2024, 6), ym(2031, 12));
        }
    }

    @Test
    void validityOrderOfTheInputDoesNotMatter() {
        PeriodResolver a = PeriodResolver.operative(List.of(new CycleConfig(ym(2028, 1), 1), new CycleConfig(ym(2027, 1), 15)));
        PeriodResolver b = PeriodResolver.operative(List.of(new CycleConfig(ym(2027, 1), 15), new CycleConfig(ym(2028, 1), 1)));
        for (YearMonth label = ym(2026, 1); !label.isAfter(ym(2029, 12)); label = label.plusMonths(1)) {
            assertThat(a.resolve(label)).isEqualTo(b.resolve(label));
        }
    }

    @Test
    void coveringReturnsTheCyclesOfBothEnds() {
        PeriodResolver r = op(ym(2027, 1), 15);
        List<ResolvedPeriod> periods = r.covering(d(2026, 12, 10), d(2027, 2, 20));
        assertThat(periods).extracting(ResolvedPeriod::label).containsExactly(ym(2026, 12), ym(2027, 1), ym(2027, 2), ym(2027, 3));
        assertThat(periods.getFirst().contains(d(2026, 12, 10))).isTrue();
        assertThat(periods.getLast().contains(d(2027, 2, 20))).isTrue();
    }

    // ---------------------------------------------------------------- validation

    @Test
    void startDayOutsideOneToTwentyEightIsRejected() {
        for (int invalid : new int[]{0, 29, 31, -1}) {
            assertThatThrownBy(() -> new CycleConfig(ym(2027, 1), invalid)).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_CONFIG_INVALID_DAY"));
            assertThatThrownBy(() -> PeriodResolver.retrospective(invalid)).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_CONFIG_INVALID_DAY"));
        }
    }

    @Test
    void pendingValidityIsOneWhoseFirstCycleOpensAfterToday() {
        CycleConfig c = new CycleConfig(ym(2027, 1), 15);
        assertThat(PeriodConfigRules.firstDay(c)).isEqualTo(d(2026, 12, 15));
        assertThat(PeriodConfigRules.isPending(c, d(2026, 12, 14))).isTrue();
        assertThat(PeriodConfigRules.isPending(c, d(2026, 12, 15))).isFalse();
        assertThat(PeriodConfigRules.firstDay(new CycleConfig(ym(2027, 3), 1))).isEqualTo(d(2027, 3, 1));
    }

    // ---------------------------------------------------------------- helpers

    private static void assertContiguousAndInverse(PeriodResolver r, YearMonth first, YearMonth last) {
        ResolvedPeriod previous = null;
        for (YearMonth label = first; !label.isAfter(last); label = label.plusMonths(1)) {
            ResolvedPeriod p = r.resolve(label);
            assertThat(p.start()).as("start of %s", label).isBeforeOrEqualTo(p.end());
            if (previous != null) {
                assertThat(ChronoUnit.DAYS.between(previous.end(), p.start())).as("%s follows %s with no gap and no overlap", label, previous.label()).isEqualTo(1);
            }
            assertThat(p.days()).as("length of %s", label).isBetween(1, 62);
            // etiqueta(fecha) o rango = identidad, for every day of the period
            for (LocalDate day = p.start(); !day.isAfter(p.end()); day = day.plusDays(1)) {
                assertThat(r.labelOf(day)).as("labelOf(%s)", day).isEqualTo(label);
            }
            previous = p;
        }
    }
}
