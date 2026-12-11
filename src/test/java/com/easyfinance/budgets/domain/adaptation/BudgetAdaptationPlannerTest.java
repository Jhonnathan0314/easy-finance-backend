package com.easyfinance.budgets.domain.adaptation;

import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner.Action;
import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner.ConfigRef;
import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner.Entry;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetAdaptationPlannerTest {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);
    private static final PeriodResolver DAY15_FROM_2027_01 = PeriodResolver.operative(List.of(new CycleConfig(YearMonth.of(2027, 1), 15)));

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    private static Budget calendar(long id, int year, int month) {
        YearMonth ym = YearMonth.of(year, month);
        return Budget.restore(id, 1L, year, month, "B", BudgetStatus.ACTIVE, PeriodType.CALENDAR_MONTH, ym.atDay(1), ym.atEndOfMonth(), T0, T0);
    }

    private static Budget stored(long id, int year, int month, PeriodType type, String start, String end) {
        return Budget.restore(id, 1L, year, month, "B", BudgetStatus.ACTIVE, type, d(start), d(end), T0, T0);
    }

    /** Calendar budgets Nov 2026 .. Mar 2027 (ids 1..5 = 2026-11, 2026-12, 2027-01, 2027-02, 2027-03). */
    private static List<Budget> calendarBudgets() {
        List<Budget> list = new ArrayList<>();
        long id = 1;
        for (YearMonth ym = YearMonth.of(2026, 11); !ym.isAfter(YearMonth.of(2027, 3)); ym = ym.plusMonths(1)) {
            list.add(calendar(id++, ym.getYear(), ym.getMonthValue()));
        }
        return list;
    }

    private static Entry entry(List<Entry> entries, long id) {
        return entries.stream().filter(e -> e.budget().id() == id).findFirst().orElseThrow();
    }

    @Test
    void targetsFollowTheOperativeResolverAndHistoricalBudgetsAreNoChange() {
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, TODAY);

        assertThat(entry(entries, 1).action()).as("2026-11 stays calendar").isEqualTo(Action.NO_CHANGE);
        Entry dec = entry(entries, 2);
        assertThat(dec.action()).isEqualTo(Action.ADAPT);
        assertThat(dec.target().start()).isEqualTo(d("2026-12-01"));
        assertThat(dec.target().end()).isEqualTo(d("2026-12-14"));
        assertThat(dec.target().transition()).isTrue();
        assertThat(dec.target().type()).isEqualTo(PeriodType.FINANCIAL_CYCLE);
        Entry jan = entry(entries, 3);
        assertThat(jan.target().start()).isEqualTo(d("2026-12-15"));
        assertThat(jan.target().end()).isEqualTo(d("2027-01-14"));
        assertThat(entry(entries, 4).target().start()).isEqualTo(d("2027-01-15"));
        assertThat(entry(entries, 4).target().end()).isEqualTo(d("2027-02-14"));
    }

    @Test
    void anAlreadyAdaptedBudgetIsNoChange() {
        Budget jan = stored(3, 2027, 1, PeriodType.FINANCIAL_CYCLE, "2026-12-15", "2027-01-14");
        assertThat(BudgetAdaptationPlanner.evaluate(List.of(jan), DAY15_FROM_2027_01, TODAY).getFirst().action()).isEqualTo(Action.NO_CHANGE);
    }

    @Test
    void closedPeriodBlocksWhenTheCurrentRangeEndedBeforeTheBusinessDate() {
        // business date 2027-01-20: December's calendar range (ends 12-31) and its target (ends 12-14) are in the past; January's target ends 01-14, also past
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, d("2027-01-20"));
        Entry dec = entry(entries, 2);
        assertThat(dec.action()).isEqualTo(Action.BLOCKED);
        assertThat(dec.blockers()).extracting(BudgetAdaptationPlanner.Blocker::code).contains(BudgetAdaptationPlanner.PERIOD_CLOSED);
        Entry jan = entry(entries, 3);
        assertThat(jan.action()).as("current ends 01-31 (open) but the target ends 01-14 (closed)").isEqualTo(Action.BLOCKED);
        assertThat(jan.blockers()).extracting(BudgetAdaptationPlanner.Blocker::code).containsExactly(BudgetAdaptationPlanner.PERIOD_CLOSED);
        assertThat(entry(entries, 4).action()).as("February: open now and target open").isEqualTo(Action.ADAPT);
        assertThat(entry(entries, 1).action()).as("history without change is never blocked").isEqualTo(Action.NO_CHANGE);
    }

    @Test
    void theBusinessDateInsideTheTargetIsNotClosed() {
        // last day of December's target: still open
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, d("2026-12-14"));
        assertThat(entry(entries, 2).action()).isEqualTo(Action.ADAPT);
        assertThat(BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, d("2026-12-15")).stream().filter(e -> e.budget().id() == 2).findFirst().orElseThrow().action())
                .isEqualTo(Action.BLOCKED);
    }

    @Test
    void finalStateOverlapWithANonAdaptedBudgetBlocksTheMovingOne() {
        // December is blocked (closed by the clock) and keeps 12-01..12-31; January's target 12-15..01-14 would overlap it
        List<Budget> budgets = List.of(calendar(2, 2026, 12), calendar(3, 2027, 1));
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(budgets, DAY15_FROM_2027_01, d("2027-01-05"));
        assertThat(entry(entries, 2).action()).isEqualTo(Action.BLOCKED); // closed
        BudgetAdaptationPlanner.checkOverlaps(entries);
        Entry jan = entry(entries, 3);
        assertThat(jan.blockers()).extracting(BudgetAdaptationPlanner.Blocker::code).contains(BudgetAdaptationPlanner.PERIOD_OVERLAP);
    }

    @Test
    void noOverlapsWhenAllTheChainIsAdapted() {
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, TODAY);
        BudgetAdaptationPlanner.checkOverlaps(entries);
        assertThat(entries).allSatisfy(e -> assertThat(e.action()).isNotEqualTo(Action.BLOCKED));
    }

    @Test
    void ascendingOrderWhenTheChainMovesForwardInTime() {
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, TODAY);
        var result = BudgetAdaptationPlanner.order(entries);
        assertThat(result.stuck()).isEmpty();
        assertThat(result.ordered()).extracting(e -> e.budget().id()).containsExactly(2L, 3L, 4L, 5L);
        assertOrderIsSafe(entries, result.ordered());
    }

    @Test
    void descendingOrderWhenTheChainMovesLater() {
        // validities: day 15 since 2026-06, back to day 1 from 2027-02. Stored as 15-day cycles; targets extend later (2027-01 = 12-15..01-31, 2027-02 = 02-01..02-28, 2027-03 = 03-01..03-31)
        PeriodResolver back = PeriodResolver.operative(List.of(new CycleConfig(YearMonth.of(2026, 6), 15), new CycleConfig(YearMonth.of(2027, 2), 1)));
        List<Budget> budgets = List.of(
                stored(10, 2027, 1, PeriodType.FINANCIAL_CYCLE, "2026-12-15", "2027-01-14"),
                stored(11, 2027, 2, PeriodType.FINANCIAL_CYCLE, "2027-01-15", "2027-02-14"),
                stored(12, 2027, 3, PeriodType.FINANCIAL_CYCLE, "2027-02-15", "2027-03-14"));
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(budgets, back, TODAY);
        assertThat(entries).allSatisfy(e -> assertThat(e.action()).isEqualTo(Action.ADAPT));
        BudgetAdaptationPlanner.checkOverlaps(entries);
        assertThat(entries).allSatisfy(e -> assertThat(e.action()).isEqualTo(Action.ADAPT));
        var result = BudgetAdaptationPlanner.order(entries);
        assertThat(result.stuck()).isEmpty();
        assertThat(result.ordered()).extracting(e -> e.budget().id()).containsExactly(12L, 11L, 10L);
        assertOrderIsSafe(entries, result.ordered());
    }

    @Test
    void unsatisfiableOrderBlocksBothBudgetsThatSwapPlaces() {
        // 2027-01 is stored where 2027-02 must be and vice versa: the final state is valid but no UPDATE sequence avoids a transient overlap
        List<Budget> budgets = List.of(
                stored(20, 2027, 1, PeriodType.FINANCIAL_CYCLE, "2027-01-15", "2027-02-14"),
                stored(21, 2027, 2, PeriodType.FINANCIAL_CYCLE, "2026-12-15", "2027-01-14"));
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(budgets, DAY15_FROM_2027_01, TODAY);
        BudgetAdaptationPlanner.checkOverlaps(entries);
        assertThat(entries).allSatisfy(e -> assertThat(e.action()).as("no final overlap").isEqualTo(Action.ADAPT));
        assertThat(BudgetAdaptationPlanner.order(entries).stuck()).hasSize(2);
        BudgetAdaptationPlanner.checkOrder(entries);
        assertThat(entries).allSatisfy(e -> {
            assertThat(e.action()).isEqualTo(Action.BLOCKED);
            assertThat(e.blockers()).extracting(BudgetAdaptationPlanner.Blocker::code).containsExactly(BudgetAdaptationPlanner.ORDER_UNSATISFIABLE);
        });
    }

    @Test
    void hashIsStableAndSensitiveToEveryRelevantInput() {
        List<ConfigRef> configs = List.of(new ConfigRef(15, 2027, 1));
        List<Entry> base = BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, TODAY);
        String h = BudgetAdaptationPlanner.hash(1L, configs, base);
        assertThat(h).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(BudgetAdaptationPlanner.hash(1L, configs, BudgetAdaptationPlanner.evaluate(calendarBudgets(), DAY15_FROM_2027_01, TODAY))).isEqualTo(h);

        List<Budget> shuffled = new ArrayList<>(calendarBudgets());
        Collections.reverse(shuffled);
        assertThat(BudgetAdaptationPlanner.hash(1L, configs, BudgetAdaptationPlanner.evaluate(shuffled, DAY15_FROM_2027_01, TODAY))).as("input order is irrelevant").isEqualTo(h);

        assertThat(BudgetAdaptationPlanner.hash(2L, configs, base)).as("account").isNotEqualTo(h);
        assertThat(BudgetAdaptationPlanner.hash(1L, List.of(new ConfigRef(15, 2027, 2)), base)).as("validity").isNotEqualTo(h);
        assertThat(BudgetAdaptationPlanner.hash(1L, List.of(), base)).as("no validity").isNotEqualTo(h);

        List<Budget> touched = new ArrayList<>(calendarBudgets());
        Budget feb = touched.get(3);
        touched.set(3, Budget.restore(feb.id(), 1L, feb.year(), feb.month(), "renamed", BudgetStatus.ACTIVE, feb.periodType(), feb.periodStart(), feb.periodEnd(), T0, T0.plusSeconds(1)));
        assertThat(BudgetAdaptationPlanner.hash(1L, configs, BudgetAdaptationPlanner.evaluate(touched, DAY15_FROM_2027_01, TODAY))).as("updatedAt of an ADAPT item").isNotEqualTo(h);

        List<Budget> historicalTouched = new ArrayList<>(calendarBudgets());
        Budget nov = historicalTouched.get(0);
        historicalTouched.set(0, Budget.restore(nov.id(), 1L, nov.year(), nov.month(), "renamed", BudgetStatus.ACTIVE, nov.periodType(), nov.periodStart(), nov.periodEnd(), T0, T0.plusSeconds(1)));
        assertThat(BudgetAdaptationPlanner.hash(1L, configs, BudgetAdaptationPlanner.evaluate(historicalTouched, DAY15_FROM_2027_01, TODAY))).as("NO_CHANGE items are not part of the hash").isEqualTo(h);

        List<Budget> moved = new ArrayList<>(calendarBudgets());
        moved.set(3, stored(4, 2027, 2, PeriodType.CALENDAR_MONTH, "2027-02-01", "2027-02-27"));
        assertThat(BudgetAdaptationPlanner.hash(1L, configs, BudgetAdaptationPlanner.evaluate(moved, DAY15_FROM_2027_01, TODAY))).as("current range").isNotEqualTo(h);
    }

    /** Applies the order step by step and asserts that no intermediate state overlaps. */
    private static void assertOrderIsSafe(List<Entry> all, List<Entry> ordered) {
        java.util.Map<Long, LocalDate[]> state = new java.util.HashMap<>();
        all.forEach(e -> state.put(e.budget().id(), new LocalDate[]{e.budget().periodStart(), e.budget().periodEnd()}));
        for (Entry e : ordered) {
            state.put(e.budget().id(), new LocalDate[]{e.target().start(), e.target().end()});
            var values = new ArrayList<>(state.values());
            for (int i = 0; i < values.size(); i++) {
                for (int j = i + 1; j < values.size(); j++) {
                    assertThat(BudgetAdaptationPlanner.overlaps(values.get(i)[0], values.get(i)[1], values.get(j)[0], values.get(j)[1]))
                            .as("transient overlap after moving budget %d", e.budget().id()).isFalse();
                }
            }
        }
    }
}
