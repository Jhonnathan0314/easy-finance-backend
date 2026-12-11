package com.easyfinance.budgets.domain.adaptation;

import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.ResolvedPeriod;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure rules of the budget period adaptation (COR-04B): target resolution, closed periods, overlaps of the FINAL state, a safe application order
 * (every UPDATE must not overlap the state in force at that moment, because the overlap trigger is row level and not deferrable) and the stable plan hash.
 * No clock, no I/O: the business date is a parameter.
 */
public final class BudgetAdaptationPlanner {

    public static final String PERIOD_CLOSED = "BUDGET_PERIOD_CLOSED";
    public static final String IMPACT_PENDING = "BUDGET_IMPACT_PENDING";
    public static final String IMPACT_OUT_OF_RANGE = "BUDGET_IMPACT_OUT_OF_RANGE";
    public static final String PERIOD_OVERLAP = "BUDGET_PERIOD_OVERLAP";
    public static final String ORDER_UNSATISFIABLE = "BUDGET_ADAPTATION_ORDER_UNSATISFIABLE";

    private BudgetAdaptationPlanner() {
    }

    public enum Action {ADAPT, NO_CHANGE, BLOCKED}

    public record Blocker(String code, String message) {
    }

    /** Stored validity as used by the hash. */
    public record ConfigRef(int cycleStartDay, int effectiveYear, int effectiveMonth) {
    }

    /** One budget with its target. Blockers are added by the rules; the action is derived. */
    public static final class Entry {
        private final Budget budget;
        private final ResolvedPeriod target;
        private final List<Blocker> blockers = new ArrayList<>();

        public Entry(Budget budget, ResolvedPeriod target) {
            this.budget = budget;
            this.target = target;
        }

        public Budget budget() {
            return budget;
        }

        public ResolvedPeriod target() {
            return target;
        }

        public List<Blocker> blockers() {
            return List.copyOf(blockers);
        }

        public void block(String code, String message) {
            blockers.add(new Blocker(code, message));
        }

        /** The target differs from the stored snapshot (type or range). */
        public boolean changes() {
            return budget.periodType() != target.type() || !target.sameRange(budget.periodStart(), budget.periodEnd());
        }

        public Action action() {
            if (!changes()) {
                return Action.NO_CHANGE;
            }
            return blockers.isEmpty() ? Action.ADAPT : Action.BLOCKED;
        }

        /** Range this budget will have once the plan is applied (the stored one while it is not an ADAPT). */
        LocalDate finalStart() {
            return action() == Action.ADAPT ? target.start() : budget.periodStart();
        }

        LocalDate finalEnd() {
            return action() == Action.ADAPT ? target.end() : budget.periodEnd();
        }
    }

    public record OrderResult(List<Entry> ordered, List<Entry> stuck) {
    }

    /** Target of every budget with the operative resolver; changing budgets whose current or target range ended before {@code today} are blocked (BUDGET_PERIOD_CLOSED). */
    public static List<Entry> evaluate(List<Budget> budgets, PeriodResolver resolver, LocalDate today) {
        List<Entry> entries = new ArrayList<>();
        for (Budget budget : budgets.stream().sorted(Comparator.comparing(Budget::year).thenComparing(Budget::month)).toList()) {
            Entry entry = new Entry(budget, resolver.resolve(budget.label()));
            if (entry.changes()) {
                if (budget.periodEnd().isBefore(today)) {
                    entry.block(PERIOD_CLOSED, "The current range of the budget ended on " + budget.periodEnd() + ", before the business date " + today + ".");
                }
                if (entry.target().end().isBefore(today)) {
                    entry.block(PERIOD_CLOSED, "The target range of the budget ends on " + entry.target().end() + ", before the business date " + today + ".");
                }
            }
            entries.add(entry);
        }
        return entries;
    }

    /** The final state of ALL budgets (adapted ones at their target, the rest as stored) must not overlap; offending ADAPT entries are blocked. */
    public static void checkOverlaps(List<Entry> entries) {
        int n = entries.size();
        LocalDate[] start = new LocalDate[n];
        LocalDate[] end = new LocalDate[n];
        boolean[] adapt = new boolean[n];
        for (int i = 0; i < n; i++) { // snapshot first: blocking an entry while scanning must not change the comparison of the others
            start[i] = entries.get(i).finalStart();
            end[i] = entries.get(i).finalEnd();
            adapt[i] = entries.get(i).action() == Action.ADAPT;
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (!overlaps(start[i], end[i], start[j], end[j])) {
                    continue;
                }
                if (adapt[i]) {
                    entries.get(i).block(PERIOD_OVERLAP, "Target " + start[i] + ".." + end[i] + " would overlap budget " + label(entries.get(j)) + " (" + start[j] + ".." + end[j] + ").");
                }
                if (adapt[j]) {
                    entries.get(j).block(PERIOD_OVERLAP, "Target " + start[j] + ".." + end[j] + " would overlap budget " + label(entries.get(i)) + " (" + start[i] + ".." + end[i] + ").");
                }
            }
        }
    }

    /**
     * Application order: repeatedly picks (earliest target first, so ascending chronological order when possible) an ADAPT entry whose target does not overlap
     * the CURRENT range of any other budget at that moment, then treats it as applied. Entries that can never be picked (e.g. two budgets swapping places) are {@code stuck}.
     */
    public static OrderResult order(List<Entry> entries) {
        Map<Long, LocalDate[]> state = new HashMap<>();
        for (Entry e : entries) {
            state.put(e.budget().id(), new LocalDate[]{e.budget().periodStart(), e.budget().periodEnd()});
        }
        List<Entry> pending = new ArrayList<>(entries.stream().filter(e -> e.action() == Action.ADAPT)
                .sorted(Comparator.comparing((Entry e) -> e.target().start()).thenComparing(e -> e.budget().id())).toList());
        List<Entry> ordered = new ArrayList<>();
        while (!pending.isEmpty()) {
            Entry next = null;
            for (Entry candidate : pending) {
                if (state.entrySet().stream().noneMatch(s -> !s.getKey().equals(candidate.budget().id())
                        && overlaps(candidate.target().start(), candidate.target().end(), s.getValue()[0], s.getValue()[1]))) {
                    next = candidate;
                    break;
                }
            }
            if (next == null) {
                return new OrderResult(ordered, List.copyOf(pending));
            }
            pending.remove(next);
            ordered.add(next);
            state.put(next.budget().id(), new LocalDate[]{next.target().start(), next.target().end()});
        }
        return new OrderResult(ordered, List.of());
    }

    /** Blocks the entries {@link #order} cannot place (BUDGET_ADAPTATION_ORDER_UNSATISFIABLE). */
    public static void checkOrder(List<Entry> entries) {
        for (Entry stuck : order(entries).stuck()) {
            stuck.block(ORDER_UNSATISFIABLE, "No update order exists that avoids overlapping budgets while moving " + label(stuck) + ".");
        }
    }

    /**
     * SHA-256 (hex) of: account, validities (sorted) and, for every ADAPT entry by budget id: id, updatedAt (version), current type/range, target type/range.
     * Any relevant concurrent change (another PUT of a budget, a new validity, a moved range) changes it.
     */
    public static String hash(Long accountId, List<ConfigRef> configs, List<Entry> entries) {
        StringBuilder canonical = new StringBuilder("COR04B-v1|account=").append(accountId).append("|configs=");
        configs.stream().sorted(Comparator.comparingInt(ConfigRef::effectiveYear).thenComparingInt(ConfigRef::effectiveMonth).thenComparingInt(ConfigRef::cycleStartDay))
                .forEach(c -> canonical.append(c.cycleStartDay()).append('@').append(c.effectiveYear()).append('-').append(c.effectiveMonth()).append(';'));
        canonical.append("|items=");
        entries.stream().filter(e -> e.action() == Action.ADAPT).sorted(Comparator.comparing(e -> e.budget().id())).forEach(e -> {
            Budget b = e.budget();
            canonical.append(b.id()).append(',').append(b.updatedAt()).append(',')
                    .append(b.periodType()).append(',').append(b.periodStart()).append(',').append(b.periodEnd()).append(',')
                    .append(e.target().type()).append(',').append(e.target().start()).append(',').append(e.target().end()).append(';');
        });
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte x : digest) {
                hex.append(String.format("%02x", x));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static List<ConfigRef> configRefs(List<CycleConfig> configs) {
        return configs.stream().map(c -> new ConfigRef(c.cycleStartDay(), c.effective().getYear(), c.effective().getMonthValue())).toList();
    }

    public static boolean overlaps(LocalDate startA, LocalDate endA, LocalDate startB, LocalDate endB) {
        return !startA.isAfter(endB) && !endA.isBefore(startB);
    }

    private static String label(Entry e) {
        return e.budget().year() + "-" + String.format("%02d", e.budget().month());
    }

    /** Contiguity helper for callers/tests: true when the ranges sorted by start leave no gap and no overlap. */
    public static boolean contiguous(List<LocalDate[]> ranges) {
        List<LocalDate[]> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparing(r -> r[0]));
        Set<Integer> bad = new HashSet<>();
        for (int i = 1; i < sorted.size(); i++) {
            if (!sorted.get(i - 1)[1].plusDays(1).equals(sorted.get(i)[0])) {
                bad.add(i);
            }
        }
        return bad.isEmpty();
    }
}
