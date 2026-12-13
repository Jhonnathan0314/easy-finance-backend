package com.easyfinance.cards;

import com.easyfinance.cards.domain.BillingCalendar;
import com.easyfinance.cards.domain.BillingCalendar.CutRule;
import com.easyfinance.cards.domain.BillingCalendar.Declared;
import com.easyfinance.cards.domain.BillingCalendar.DueRule;
import com.easyfinance.cards.domain.BillingCalendar.Period;
import com.easyfinance.cards.domain.BillingCalendar.Terms;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Calendar properties: contiguity (every day belongs to exactly ONE period), short months, due dates crossing month / year, terms transitions and PER_STATEMENT. */
class BillingCalendarPropertiesTest {

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    private static Terms fixed(long id, String from, String to, int cut, DueRule due, Integer dueDays, Integer dueDay) {
        return new Terms(id, d(from), to == null ? null : d(to), null, CutRule.FIXED_DAY, cut, due, dueDays, dueDay);
    }

    private static void assertPartition(List<Period> periods, LocalDate from, LocalDate asOf) {
        assertThat(periods).isNotEmpty();
        assertThat(periods.get(0).start()).isEqualTo(from);
        for (int i = 0; i < periods.size(); i++) {
            Period p = periods.get(i);
            if (p.cut() != null) {
                assertThat(p.cut()).as("cut >= start of period %d", i).isAfterOrEqualTo(p.start());
            }
            if (i > 0) {
                assertThat(p.start()).as("contiguous period %d", i).isEqualTo(periods.get(i - 1).cut().plusDays(1));
            }
        }
        Period last = periods.get(periods.size() - 1);
        for (LocalDate day = from; !day.isAfter(asOf); day = day.plusDays(1)) {
            final LocalDate x = day;
            long owners = periods.stream().filter(p -> !x.isBefore(p.start()) && (p.cut() == null || !x.isAfter(p.cut()))).count();
            assertThat(owners).as("day %s belongs to exactly one period", x).isEqualTo(1);
        }
        assertThat(last.cut() == null || !last.cut().isBefore(asOf)).isTrue();
    }

    @Test
    void everyDayBelongsToExactlyOnePeriodForAnySequenceOfCutDayChanges() {
        int[] days = {1, 10, 15, 28, 29, 30, 31};
        for (int c1 : days) {
            for (int c2 : days) {
                for (int switchOffset = 0; switchOffset < 60; switchOffset += 7) {
                    LocalDate change = d("2027-01-10").plusDays(switchOffset);
                    List<Terms> versions = List.of(fixed(1, "2026-11-01", change.minusDays(1).toString(), c1, DueRule.DAYS_AFTER_CUT, 20, null),
                            fixed(2, change.toString(), null, c2, DueRule.DAYS_AFTER_CUT, 20, null));
                    LocalDate asOf = d("2027-08-20");
                    List<Period> periods = BillingCalendar.build(versions, List.of(), d("2026-11-01"), asOf);
                    assertPartition(periods, d("2026-11-01"), asOf);
                }
            }
        }
    }

    @Test
    void shortMonthsUseTheLastDayAndDueDatesCrossMonthAndYear() {
        for (int cut : new int[]{29, 30, 31}) {
            assertThat(BillingCalendar.effectiveCut(cut, YearMonth.of(2027, 2))).isEqualTo(d("2027-02-28"));
            assertThat(BillingCalendar.effectiveCut(cut, YearMonth.of(2028, 2))).isEqualTo(cut == 29 ? d("2028-02-29") : d("2028-02-29"));
        }
        assertThat(BillingCalendar.effectiveCut(31, YearMonth.of(2027, 4))).isEqualTo(d("2027-04-30"));
        assertThat(BillingCalendar.effectiveCut(30, YearMonth.of(2027, 4))).isEqualTo(d("2027-04-30"));
        Terms days = fixed(1, "2026-01-01", null, 20, DueRule.DAYS_AFTER_CUT, 20, null);
        assertThat(BillingCalendar.dueDate(days, d("2026-12-20")).orElseThrow()).isEqualTo(d("2027-01-09"));         // crosses the year
        assertThat(BillingCalendar.dueDate(days, d("2027-02-28")).orElseThrow()).isEqualTo(d("2027-03-20"));
        Terms fixedDue = fixed(2, "2026-01-01", null, 25, DueRule.FIXED_DAY, null, 5);
        assertThat(BillingCalendar.dueDate(fixedDue, d("2026-12-25")).orElseThrow()).isEqualTo(d("2027-01-05"));      // next month / next year
        Terms lateDue = fixed(3, "2026-01-01", null, 10, DueRule.FIXED_DAY, null, 30);
        assertThat(BillingCalendar.dueDate(lateDue, d("2027-01-10")).orElseThrow()).isEqualTo(d("2027-01-30"));       // same month
        assertThat(BillingCalendar.dueDate(lateDue, d("2027-02-10")).orElseThrow()).isEqualTo(d("2027-02-28"));       // last day of a short month
        Terms c31 = fixed(4, "2026-01-01", null, 31, DueRule.FIXED_DAY, null, 30);
        assertThat(BillingCalendar.dueDate(c31, d("2027-02-28")).orElseThrow()).isEqualTo(d("2027-03-30"));           // nominal cut 31 > due 30: next month
        List<Period> periods = BillingCalendar.build(List.of(fixed(5, "2027-01-01", null, 31, DueRule.DAYS_AFTER_CUT, 10, null)), List.of(), d("2027-01-01"), d("2027-05-15"));
        assertThat(periods.stream().map(Period::cut).limit(4).toList()).containsExactly(d("2027-01-31"), d("2027-02-28"), d("2027-03-31"), d("2027-04-30"));
        assertPartition(periods, d("2027-01-01"), d("2027-05-15"));
    }

    @Test
    void cutDayTransitionsAreFlaggedAndNeverLeaveGaps() {
        // 15 -> 30
        List<Period> up = BillingCalendar.build(List.of(fixed(1, "2027-01-01", "2027-03-09", 15, DueRule.DAYS_AFTER_CUT, 20, null), fixed(2, "2027-03-10", null, 30, DueRule.DAYS_AFTER_CUT, 20, null)),
                List.of(), d("2027-01-01"), d("2027-06-30"));
        assertPartition(up, d("2027-01-01"), d("2027-06-30"));
        assertThat(up.stream().flatMap(p -> p.flags().stream())).contains("TRANSITION_BILLING_PERIOD");
        // 30 -> 10
        List<Period> down = BillingCalendar.build(List.of(fixed(1, "2027-01-01", "2027-03-04", 30, DueRule.DAYS_AFTER_CUT, 20, null), fixed(2, "2027-03-05", null, 10, DueRule.DAYS_AFTER_CUT, 20, null)),
                List.of(), d("2027-01-01"), d("2027-06-30"));
        assertPartition(down, d("2027-01-01"), d("2027-06-30"));
        assertThat(down.stream().flatMap(p -> p.flags().stream())).contains("TRANSITION_BILLING_PERIOD");
        assertThat(down.stream().flatMap(p -> p.flags().stream()).anyMatch(f -> f.equals("SHORT_BILLING_PERIOD") || f.equals("LONG_BILLING_PERIOD"))).isTrue();
    }

    @Test
    void perStatementNeverEstimatesBeyondTheLastDeclaredStatement() {
        Terms perStatement = new Terms(1, d("2027-01-01"), null, null, CutRule.PER_STATEMENT, null, DueRule.PER_STATEMENT, null, null);
        List<Period> none = BillingCalendar.build(List.of(perStatement), List.of(), d("2027-01-01"), d("2027-03-20"));
        assertThat(none).hasSize(1);
        assertThat(none.get(0).cutBasis()).isEqualTo(BillingCalendar.NOT_ESTIMABLE);
        assertThat(none.get(0).cut()).isNull();
        List<Declared> declared = List.of(new Declared(10, d("2027-01-01"), d("2027-01-17"), d("2027-02-05")), new Declared(11, d("2027-01-18"), d("2027-02-16"), null));
        List<Period> chained = BillingCalendar.build(List.of(perStatement), declared, d("2027-01-01"), d("2027-03-20"));
        assertThat(chained.get(0).cut()).isEqualTo(d("2027-01-17"));
        assertThat(chained.get(0).cutBasis()).isEqualTo(BillingCalendar.DECLARED);
        assertThat(chained.get(1).start()).isEqualTo(d("2027-01-18"));                 // period_start = previous cut + 1
        assertThat(chained.get(1).due()).isNull();
        assertThat(chained.get(1).dueBasis()).isEqualTo(BillingCalendar.NOT_ESTIMABLE);
        Period tail = chained.get(2);
        assertThat(tail.start()).isEqualTo(d("2027-02-17"));
        assertThat(tail.cut()).isNull();                                               // nothing estimated after the last declared statement
        assertThat(tail.cutBasis()).isEqualTo(BillingCalendar.NOT_ESTIMABLE);
        assertThat(chained).hasSize(3);
    }
}
