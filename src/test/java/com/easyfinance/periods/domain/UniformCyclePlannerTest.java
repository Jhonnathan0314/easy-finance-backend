package com.easyfinance.periods.domain;

import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetChange;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactMove;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.Plan;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** CICLOS-01 F2: the pure plan of applyUniform. Properties (I2, I3, I5, I11) and the safety of the two-pass order against the non-deferrable constraints. */
class UniformCyclePlannerTest {

    private static final YearMonth FIRST = YearMonth.of(2024, 1);
    private static final YearMonth LAST = YearMonth.of(2030, 12);

    /** Calendar budgets for FIRST..LAST (ids 1..n by label). */
    private static List<BudgetRow> calendarBudgets() {
        List<BudgetRow> rows = new ArrayList<>();
        long id = 1;
        for (YearMonth ym = FIRST; !ym.isAfter(LAST); ym = ym.plusMonths(1)) {
            rows.add(new BudgetRow(id++, ym.getYear(), ym.getMonthValue(), "ACTIVE", "CALENDAR_MONTH", ym.atDay(1), ym.atEndOfMonth()));
        }
        return rows;
    }

    private static List<BudgetRow> budgetsAt(int day) {
        PeriodResolver r = UniformCyclePlanner.uniformResolver(day);
        List<BudgetRow> rows = new ArrayList<>();
        long id = 1;
        for (YearMonth ym = FIRST; !ym.isAfter(LAST); ym = ym.plusMonths(1)) {
            ResolvedPeriod p = r.resolve(ym);
            rows.add(new BudgetRow(id++, ym.getYear(), ym.getMonthValue(), "ACTIVE", p.type().name(), p.start(), p.end()));
        }
        return rows;
    }

    /** Impacts of one debt placed the way the current model places them: in the budget whose window contains each installment date. */
    private static List<ImpactRow> impactsAt(int day, long debtId, LocalDate start, int count, long firstImpactId) {
        PeriodResolver r = UniformCyclePlanner.uniformResolver(day);
        List<ImpactRow> rows = new ArrayList<>();
        for (int n = 0; n < count; n++) {
            YearMonth label = r.labelOf(start.plusMonths(n));
            long budgetId = (label.getYear() - FIRST.getYear()) * 12L + label.getMonthValue();
            rows.add(new ImpactRow(firstImpactId + n, debtId, budgetId, 1000 + firstImpactId + n, label.getYear(), label.getMonthValue(), "ACTIVE",
                    BigDecimal.TEN, BigDecimal.ZERO, start, count));
        }
        return rows;
    }

    @Test
    void windowsAreContiguousAndUniformForEveryDay() {
        for (int day = 1; day <= 28; day++) {
            PeriodResolver r = UniformCyclePlanner.uniformResolver(day);
            ResolvedPeriod previous = null;
            for (YearMonth ym = FIRST; !ym.isAfter(LAST); ym = ym.plusMonths(1)) {
                ResolvedPeriod p = r.resolve(ym);
                assertThat(p.transition()).as("day %d %s", day, ym).isFalse();
                assertThat(p.type()).isEqualTo(day == 1 ? PeriodType.CALENDAR_MONTH : PeriodType.FINANCIAL_CYCLE);
                if (previous != null) {
                    assertThat(p.start()).isEqualTo(previous.end().plusDays(1));
                }
                previous = p;
            }
        }
    }

    @Test
    void theStateOfTheAccountIsAFunctionOfTheDayNotOfThePath() {
        // identical impacts/budgets placed for day X must give an EMPTY plan for X, whatever the previous day was
        for (int from : new int[]{1, 15, 25}) {
            for (int to : new int[]{1, 15, 25}) {
                List<BudgetRow> budgets = budgetsAt(from);
                List<ImpactRow> impacts = new ArrayList<>(impactsAt(from, 1, LocalDate.of(2026, 11, 20), 12, 1));
                impacts.addAll(impactsAt(from, 2, LocalDate.of(2027, 1, 31), 12, 100));
                Plan plan = UniformCyclePlanner.plan(to, budgets, impacts);
                assertThat(plan.blockers()).isEmpty();
                // apply it in memory and plan again for the same day: nothing left to do (idempotent)
                List<BudgetRow> after = applyBudgets(budgets, plan);
                List<ImpactRow> afterImpacts = applyImpacts(impacts, plan);
                assertThat(UniformCyclePlanner.plan(to, after, afterImpacts).isEmpty()).as("%d -> %d idempotent", from, to).isTrue();
                // and it equals the state placed directly for the target day
                assertThat(labelsById(afterImpacts)).as("%d -> %d", from, to).isEqualTo(labelsById(concat(impactsAt(to, 1, LocalDate.of(2026, 11, 20), 12, 1), impactsAt(to, 2, LocalDate.of(2027, 1, 31), 12, 100))));
            }
        }
    }

    @Test
    void twoPassOrderNeverViolatesTheNonDeferrableConstraintsInAnyDirection() {
        Random random = new Random(42);
        for (int round = 0; round < 400; round++) {
            int from = 1 + random.nextInt(28);
            int to = 1 + random.nextInt(28);
            List<BudgetRow> budgets = budgetsAt(from);
            List<ImpactRow> impacts = new ArrayList<>();
            long impactId = 1;
            for (int debt = 1; debt <= 6; debt++) {
                int count = 1 + random.nextInt(60);
                LocalDate start = LocalDate.of(2024, 1, 1).plusDays(random.nextInt(365 * 4));
                if (YearMonth.from(start.plusMonths(count)).isAfter(LAST.minusMonths(2))) {
                    count = Math.max(1, 20);
                }
                impacts.addAll(impactsAt(from, debt, start, count, impactId));
                impactId += 100;
            }
            Plan plan = UniformCyclePlanner.plan(to, budgets, impacts);
            assertThat(plan.blockers()).as("%d -> %d", from, to).isEmpty();
            assertOrderIsSafe(budgets, impacts, plan, from, to);
        }
    }

    /** Replays the plan step by step checking, at EVERY step, the overlap trigger (budgets) and the unique keys (debt+label) the database enforces immediately. */
    private static void assertOrderIsSafe(List<BudgetRow> budgets, List<ImpactRow> impacts, Plan plan, int from, int to) {
        Map<Long, BudgetRow> current = new HashMap<>();
        budgets.forEach(b -> current.put(b.id(), b));
        for (BudgetChange change : plan.budgetChanges()) {
            BudgetRow moved = new BudgetRow(change.before().id(), change.before().year(), change.before().month(), "ACTIVE", change.target().type().name(),
                    change.target().start(), change.target().end());
            current.put(moved.id(), moved);
            for (BudgetRow other : current.values()) {
                if (other.id() != moved.id()) {
                    assertThat(other.start().isAfter(moved.end()) || other.end().isBefore(moved.start()))
                            .as("budget overlap %d->%d moving %s against %s", from, to, moved.label(), other.label()).isTrue();
                }
            }
        }
        Map<Long, YearMonth> label = new HashMap<>();
        impacts.forEach(i -> label.put(i.id(), i.label()));
        Map<Long, Long> debtOf = new HashMap<>();
        impacts.forEach(i -> debtOf.put(i.id(), i.debtId()));
        Set<String> used = new HashSet<>();
        impacts.forEach(i -> used.add(i.debtId() + "@" + i.label()));
        for (ImpactMove move : plan.impactMoves()) {
            used.remove(move.before().debtId() + "@" + label.get(move.before().id()));
            assertThat(used.add(move.before().debtId() + "@" + move.to())).as("unique (debt,label) %d->%d impact %d to %s", from, to, move.before().id(), move.to()).isTrue();
            label.put(move.before().id(), move.to());
        }
    }

    @Test
    void installmentLabelsAreUniqueAndConsecutiveForEveryStartDateAndDay() {
        // I11 (reduced grid of the 3,069,360-case property of the study): every start date of two years, incl. leap year and days 29-31, every day S, 1..24 installments
        for (int day = 1; day <= 28; day++) {
            PeriodResolver r = UniformCyclePlanner.uniformResolver(day);
            for (LocalDate start = LocalDate.of(2024, 1, 1); start.isBefore(LocalDate.of(2026, 1, 1)); start = start.plusDays(1)) {
                YearMonth previous = null;
                for (int n = 0; n < 24; n++) {
                    YearMonth label = r.labelOf(start.plusMonths(n));
                    if (previous != null) {
                        assertThat(label).as("day %d start %s n %d", day, start, n).isEqualTo(previous.plusMonths(1));
                    }
                    previous = label;
                }
            }
        }
    }

    @Test
    void closedBudgetsAndInconsistentDebtsBlockWithoutWriting() {
        List<BudgetRow> budgets = new ArrayList<>(budgetsAt(1));
        BudgetRow closed = budgets.get(30);
        budgets.set(30, new BudgetRow(closed.id(), closed.year(), closed.month(), "CLOSED", closed.periodType(), closed.start(), closed.end()));
        Plan plan = UniformCyclePlanner.plan(15, budgets, List.of());
        assertThat(plan.blockers()).extracting(UniformCyclePlanner.Blocker::code).contains("BUDGET_PERIOD_CLOSED");

        // a debt whose number of impacts does not match its installments is never guessed
        List<ImpactRow> impacts = impactsAt(1, 1, LocalDate.of(2026, 1, 20), 6, 1);
        ImpactRow broken = impacts.getFirst();
        impacts.set(0, new ImpactRow(broken.id(), broken.debtId(), broken.budgetId(), broken.subBudgetId(), broken.year(), broken.month(), broken.status(), broken.expected(), broken.paid(),
                broken.debtStartDate(), 7));
        assertThat(UniformCyclePlanner.plan(15, budgetsAt(1), impacts).blockers()).extracting(UniformCyclePlanner.Blocker::code).contains("UNIFORM_DEBT_IMPACTS_INCONSISTENT");
    }

    @Test
    void theHashChangesWithAnyChangeOfTheStateAndNotOtherwise() {
        List<BudgetRow> budgets = budgetsAt(1);
        List<ImpactRow> impacts = impactsAt(1, 1, LocalDate.of(2026, 1, 20), 6, 1);
        String base = UniformCyclePlanner.hash(15, budgets, impacts, List.of());
        assertThat(UniformCyclePlanner.hash(15, budgets, impacts, List.of())).isEqualTo(base);
        assertThat(UniformCyclePlanner.hash(25, budgets, impacts, List.of())).isNotEqualTo(base);
        ImpactRow paid = impacts.getFirst();
        List<ImpactRow> changed = new ArrayList<>(impacts);
        changed.set(0, new ImpactRow(paid.id(), paid.debtId(), paid.budgetId(), paid.subBudgetId(), paid.year(), paid.month(), "PAID", paid.expected(), paid.expected(), paid.debtStartDate(), paid.debtInstallmentCount()));
        assertThat(UniformCyclePlanner.hash(15, budgets, changed, List.of())).isNotEqualTo(base);
        assertThat(UniformCyclePlanner.hash(15, budgets, impacts, List.of(new CycleConfig(YearMonth.of(2027, 1), 15)))).isNotEqualTo(base);
    }

    // ---- in-memory application of a plan (labels and windows only)

    private static List<BudgetRow> applyBudgets(List<BudgetRow> budgets, Plan plan) {
        Map<Long, BudgetChange> changes = new HashMap<>();
        plan.budgetChanges().forEach(c -> changes.put(c.before().id(), c));
        List<BudgetRow> out = new ArrayList<>();
        for (BudgetRow b : budgets) {
            BudgetChange c = changes.get(b.id());
            out.add(c == null ? b : new BudgetRow(b.id(), b.year(), b.month(), b.status(), c.target().type().name(), c.target().start(), c.target().end()));
        }
        plan.budgetsToCreate().forEach(c -> out.add(new BudgetRow(10_000 + out.size(), c.target().label().getYear(), c.target().label().getMonthValue(), "ACTIVE", c.target().type().name(),
                c.target().start(), c.target().end())));
        return out;
    }

    private static List<ImpactRow> applyImpacts(List<ImpactRow> impacts, Plan plan) {
        Map<Long, ImpactMove> moves = new HashMap<>();
        plan.impactMoves().forEach(m -> moves.put(m.before().id(), m));
        List<ImpactRow> out = new ArrayList<>();
        for (ImpactRow i : impacts) {
            ImpactMove m = moves.get(i.id());
            out.add(m == null ? i : new ImpactRow(i.id(), i.debtId(), i.budgetId(), i.subBudgetId(), m.to().getYear(), m.to().getMonthValue(), i.status(), i.expected(), i.paid(),
                    i.debtStartDate(), i.debtInstallmentCount()));
        }
        return out;
    }

    private static Map<Long, YearMonth> labelsById(List<ImpactRow> impacts) {
        Map<Long, YearMonth> map = new HashMap<>();
        impacts.forEach(i -> map.put(i.id(), i.label()));
        return map;
    }

    private static List<ImpactRow> concat(List<ImpactRow> a, List<ImpactRow> b) {
        List<ImpactRow> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }
}
