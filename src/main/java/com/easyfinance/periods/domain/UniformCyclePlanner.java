package com.easyfinance.periods.domain;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * CICLOS-01 F2: pure, deterministic plan of {@code applyUniform(account, day)}. The uniform model has ONE start day for every label (a single retroactive validity),
 * so the plan is a function of (day, current budgets, current debt-installment impacts): the state after applying it depends only on the day, never on the path.
 * <ul>
 *   <li>Budgets keep their (year, month) label (the anchor of the plan); only the period snapshot (type, start, end) changes to the window of the label.</li>
 *   <li>An installment impact is re-anchored from IMMUTABLE data: label = label of {@code debtStartDate + n months}, with n the ordinal of the impact inside its debt
 *       (ordered by its current label). Impact and derived sub-budget move together and keep amounts, status and identity.</li>
 *   <li>Two-pass orders keep the non-deferrable unique/overlap constraints satisfied without DDL: later-moving first (descending label), then the rest (ascending).</li>
 * </ul>
 */
public final class UniformCyclePlanner {

    public static final YearMonth RETROACTIVE_FROM = YearMonth.of(PeriodConfigRules.MIN_YEAR, 1);

    private UniformCyclePlanner() {
    }

    public record BudgetRow(long id, int year, int month, String status, String periodType, LocalDate start, LocalDate end) {
        public YearMonth label() {
            return YearMonth.of(year, month);
        }
    }

    public record ImpactRow(long id, long debtId, long budgetId, long subBudgetId, int year, int month, String status, BigDecimal expected, BigDecimal paid,
                            LocalDate debtStartDate, Integer debtInstallmentCount) {
        public YearMonth label() {
            return YearMonth.of(year, month);
        }
    }

    /** A budget whose snapshot changes. {@code later}: its start moves forward (processed first, by descending label). */
    public record BudgetChange(BudgetRow before, ResolvedPeriod target, boolean later) {
    }

    /** A budget that does not exist yet and an impact needs (created empty with the window of its label). */
    public record BudgetToCreate(ResolvedPeriod target) {
    }

    /** {@code forward}: the new label is later than the current one (processed first, by descending current label). */
    public record ImpactMove(ImpactRow before, YearMonth to, LocalDate installmentDate, boolean forward) {
        public boolean sameLabel() {
            return before.label().equals(to);
        }
    }

    public record Blocker(String code, String message) {
    }

    public record Plan(int day, PeriodResolver resolver, List<BudgetChange> budgetChanges, List<BudgetToCreate> budgetsToCreate, List<ImpactMove> impactMoves,
                       List<Blocker> blockers) {
        public boolean isEmpty() {
            return budgetChanges.isEmpty() && budgetsToCreate.isEmpty() && impactMoves.isEmpty();
        }
    }

    /** The uniform resolver of a day: one validity effective from the earliest supported label. */
    public static PeriodResolver uniformResolver(int day) {
        return PeriodResolver.operative(List.of(new CycleConfig(RETROACTIVE_FROM, CycleConfig.requireDay(day))));
    }

    public static Plan plan(int day, List<BudgetRow> budgets, List<ImpactRow> impacts) {
        PeriodResolver resolver = uniformResolver(day);
        List<Blocker> blockers = new ArrayList<>();
        Map<YearMonth, BudgetRow> budgetByLabel = new HashMap<>();
        Map<Long, BudgetRow> budgetById = new HashMap<>();
        for (BudgetRow b : budgets) {
            budgetByLabel.put(b.label(), b);
            budgetById.put(b.id(), b);
        }

        List<BudgetChange> changes = new ArrayList<>();
        for (BudgetRow b : budgets) {
            ResolvedPeriod target = resolver.resolve(b.label());
            boolean same = target.type().name().equals(b.periodType()) && target.sameRange(b.start(), b.end());
            if (same) {
                continue;
            }
            if (!"ACTIVE".equals(b.status())) {
                blockers.add(new Blocker("BUDGET_PERIOD_CLOSED", "Budget " + b.label() + " is " + b.status() + " and its period cannot change."));
            }
            changes.add(new BudgetChange(b, target, target.start().isAfter(b.start())));
        }
        changes.sort(Comparator.comparing((BudgetChange c) -> c.before().label()));

        Map<Long, List<ImpactRow>> byDebt = new TreeMap<>();
        for (ImpactRow i : impacts) {
            byDebt.computeIfAbsent(i.debtId(), k -> new ArrayList<>()).add(i);
        }
        List<ImpactMove> moves = new ArrayList<>();
        TreeSet<YearMonth> neededLabels = new TreeSet<>();
        for (Map.Entry<Long, List<ImpactRow>> entry : byDebt.entrySet()) {
            List<ImpactRow> debtImpacts = new ArrayList<>(entry.getValue());
            debtImpacts.sort(Comparator.comparing(ImpactRow::label));
            ImpactRow first = debtImpacts.getFirst();
            if (first.debtInstallmentCount() == null || first.debtInstallmentCount() != debtImpacts.size()) {
                blockers.add(new Blocker("UNIFORM_DEBT_IMPACTS_INCONSISTENT", "Debt " + first.debtId() + " has " + debtImpacts.size()
                        + " impacts but " + first.debtInstallmentCount() + " installments."));
                continue;
            }
            TreeSet<YearMonth> targets = new TreeSet<>();
            List<ImpactMove> debtMoves = new ArrayList<>();
            for (int n = 0; n < debtImpacts.size(); n++) {
                ImpactRow impact = debtImpacts.get(n);
                LocalDate installmentDate = impact.debtStartDate().plusMonths(n);
                YearMonth to = resolver.labelOf(installmentDate);
                if (!targets.add(to)) {
                    blockers.add(new Blocker("UNIFORM_DEBT_LABEL_COLLISION", "Debt " + impact.debtId() + " would place two installments in " + to + "."));
                }
                debtMoves.add(new ImpactMove(impact, to, installmentDate, to.isAfter(impact.label())));
            }
            for (ImpactMove move : debtMoves) {
                neededLabels.add(move.to());
                moves.add(move);
            }
        }
        // closed/archived budgets are neither left nor entered by a moving impact
        for (ImpactMove move : moves) {
            if (move.sameLabel()) {
                continue;
            }
            BudgetRow source = budgetById.get(move.before().budgetId());
            BudgetRow destination = budgetByLabel.get(move.to());
            if (source != null && !"ACTIVE".equals(source.status())) {
                blockers.add(new Blocker("BUDGET_PERIOD_CLOSED", "Impact " + move.before().id() + " is in " + source.label() + " (" + source.status() + ")."));
            }
            if (destination != null && !"ACTIVE".equals(destination.status())) {
                blockers.add(new Blocker("BUDGET_PERIOD_CLOSED", "Impact " + move.before().id() + " would move to " + destination.label() + " (" + destination.status() + ")."));
            }
        }
        List<BudgetToCreate> toCreate = new ArrayList<>();
        for (YearMonth label : neededLabels) {
            if (!budgetByLabel.containsKey(label)) {
                toCreate.add(new BudgetToCreate(resolver.resolve(label)));
            }
        }
        // application order (see class javadoc): forward moves by descending current label, then the rest ascending; only actual moves are kept
        List<ImpactMove> ordered = new ArrayList<>();
        moves.stream().filter(m -> !m.sameLabel() && m.forward())
                .sorted(Comparator.comparing((ImpactMove m) -> m.before().debtId()).thenComparing(m -> m.before().label(), Comparator.reverseOrder())).forEach(ordered::add);
        moves.stream().filter(m -> !m.sameLabel() && !m.forward())
                .sorted(Comparator.comparing((ImpactMove m) -> m.before().debtId()).thenComparing(m -> m.before().label())).forEach(ordered::add);

        List<BudgetChange> orderedChanges = new ArrayList<>();
        changes.stream().filter(BudgetChange::later).sorted(Comparator.comparing((BudgetChange c) -> c.before().label()).reversed()).forEach(orderedChanges::add);
        changes.stream().filter(c -> !c.later()).sorted(Comparator.comparing((BudgetChange c) -> c.before().label())).forEach(orderedChanges::add);
        return new Plan(day, resolver, orderedChanges, toCreate, ordered, blockers);
    }

    /** SHA-256 over the day and the exact state the plan was computed from: any concurrent change makes a previously shown hash stale. */
    public static String hash(int day, List<BudgetRow> budgets, List<ImpactRow> impacts, List<CycleConfig> validities) {
        return hash(day, budgets, impacts, validities, Map.of());
    }

    /**
     * {@code extras}: named fingerprints of everything else the preview shows or the operation must leave untouched (derived plan placement, manual plans, expenses, incomes with
     * their explicit assignments, debt payments, cycle-dependent recurrences): a change in any of them between the preview and the apply makes the hash stale.
     */
    public static String hash(int day, List<BudgetRow> budgets, List<ImpactRow> impacts, List<CycleConfig> validities, Map<String, String> extras) {
        StringBuilder sb = new StringBuilder("uniform:").append(day).append('\n');
        validities.stream().sorted(Comparator.comparing(CycleConfig::effective)).forEach(v -> sb.append("v:").append(v.effective()).append(':').append(v.cycleStartDay()).append('\n'));
        budgets.stream().sorted(Comparator.comparingLong(BudgetRow::id)).forEach(b -> sb.append("b:").append(b.id()).append(':').append(b.year()).append('-').append(b.month())
                .append(':').append(b.status()).append(':').append(b.periodType()).append(':').append(b.start()).append(':').append(b.end()).append('\n'));
        impacts.stream().sorted(Comparator.comparingLong(ImpactRow::id)).forEach(i -> sb.append("i:").append(i.id()).append(':').append(i.debtId()).append(':').append(i.budgetId())
                .append(':').append(i.subBudgetId()).append(':').append(i.year()).append('-').append(i.month()).append(':').append(i.status())
                .append(':').append(i.expected().toPlainString()).append(':').append(i.paid().toPlainString()).append(':').append(i.debtStartDate()).append('\n'));
        new TreeMap<>(extras).forEach((k, v) -> sb.append("x:").append(k).append('=').append(v).append('\n'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
