package com.easyfinance.forecasts.application.usecase;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import com.easyfinance.financialflows.application.service.FlowsMath;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.forecasts.application.response.ForecastViews;
import com.easyfinance.forecasts.application.response.ForecastViews.Amount;
import com.easyfinance.forecasts.application.response.ForecastViews.ForecastPeriod;
import com.easyfinance.forecasts.application.response.ForecastViews.ForecastTotals;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** EF-17 read-only, stateless projection. It never inserts or updates a financial record. */
@Service
public class ForecastUseCase {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal TEN_PERCENT = new BigDecimal("0.10");
    private final LiquidityContext ctx;
    private final JdbcTemplate jdbc;
    private final FinancialFlowsRepositoryPort events;
    private final LiquiditySnapshotService snapshots;
    private final PeriodResolutionService periods;
    private final BudgetExpenseExecutionQueryPort budgetExecution;

    public ForecastUseCase(LiquidityContext ctx, JdbcTemplate jdbc, FinancialFlowsRepositoryPort events,
                           LiquiditySnapshotService snapshots, PeriodResolutionService periods,
                           BudgetExpenseExecutionQueryPort budgetExecution) {
        this.ctx = ctx; this.jdbc = jdbc; this.events = events; this.snapshots = snapshots; this.periods = periods;
        this.budgetExecution = budgetExecution;
    }

    @Transactional(readOnly = true)
    public ForecastViews.ForecastView forecast(long accountId, String scenario, Integer horizon, PeriodType periodType, Integer cycleStartDay, LocalDate asOf,
                                               BigDecimal incomeFactor, BigDecimal expenseFactor, BigDecimal expectedIncome, BigDecimal expectedExpense) {
        ctx.reader(accountId);
        return forecastInternal(accountId, scenario, horizon, periodType, cycleStartDay, asOf, incomeFactor, expenseFactor, expectedIncome, expectedExpense);
    }

    /** Read-only internal path used by the alert scheduler; it has no user context and never writes financial data. */
    @Transactional(readOnly = true)
    public ForecastViews.ForecastView forecastForSystem(long accountId, String scenario, Integer horizon, PeriodType periodType, Integer cycleStartDay, LocalDate asOf,
                                                        BigDecimal incomeFactor, BigDecimal expenseFactor, BigDecimal expectedIncome, BigDecimal expectedExpense) {
        return forecastInternal(accountId, scenario, horizon, periodType, cycleStartDay, asOf, incomeFactor, expenseFactor, expectedIncome, expectedExpense);
    }

    private ForecastViews.ForecastView forecastInternal(long accountId, String scenario, Integer horizon, PeriodType periodType, Integer cycleStartDay, LocalDate asOf,
                                                        BigDecimal incomeFactor, BigDecimal expenseFactor, BigDecimal expectedIncome, BigDecimal expectedExpense) {
        LocalDate today = ctx.today();
        LocalDate effectiveAsOf = asOf == null ? today : asOf;
        if (effectiveAsOf.isAfter(today)) throw new BusinessRuleViolationException("FORECAST_ASOF_IN_FUTURE", "asOf cannot be after today.");
        int h = horizon == null ? 3 : horizon;
        if (h != 3 && h != 6 && h != 12) throw new BusinessRuleViolationException("FORECAST_HORIZON_INVALID", "horizon must be 3, 6 or 12.");
        String sc = scenario == null ? "BASE" : scenario.toUpperCase();
        if (!List.of("BASE", "OPTIMISTIC", "CONSERVATIVE").contains(sc)) throw new BusinessRuleViolationException("FORECAST_SCENARIO_INVALID", "scenario is invalid.");
        BigDecimal inFactor = incomeFactor == null ? defaultIncomeFactor(sc) : incomeFactor;
        BigDecimal outFactor = expenseFactor == null ? defaultExpenseFactor(sc) : expenseFactor;
        BigDecimal manualIncome = expectedIncome == null ? ZERO : expectedIncome;
        BigDecimal manualExpense = expectedExpense == null ? ZERO : expectedExpense;
        if (manualIncome.signum() < 0 || manualExpense.signum() < 0) throw new BusinessRuleViolationException("FORECAST_ASSUMPTION_INVALID", "expected amounts cannot be negative.");
        if (inFactor.signum() <= 0 || outFactor.signum() <= 0 || inFactor.compareTo(new BigDecimal("10")) > 0 || outFactor.compareTo(new BigDecimal("10")) > 0)
            throw new BusinessRuleViolationException("FORECAST_ASSUMPTION_INVALID", "scenario factors must be greater than zero and at most 10.");
        PeriodType type = periodType == null ? PeriodType.FINANCIAL_CYCLE : periodType;
        var resolver = periods.resolver(accountId, type, cycleStartDay);
        YearMonth first = resolver.labelOf(effectiveAsOf);
        List<ResolvedPeriod> resolved = resolver.range(first, first.plusMonths(h - 1L));
        // The opening balance already contains every movement on or before asOf. Read the
        // whole projection range, but only apply events strictly after asOf to the delta.
        LocalDate queryFrom = resolved.get(0).start();
        LocalDate queryTo = resolved.get(resolved.size() - 1).end();
        LocalDate cutoff = snapshots.cutoff(accountId).orElse(null);
        List<FinancialFlowsRepositoryPort.EventAgg> confirmed = queryFrom.isAfter(queryTo) ? List.of() : events.eventAggregates(accountId, queryFrom, queryTo, cutoff, null);
        // CICLOS-01 F4: the budgetary projection reads confirmed income by assigned period; cash magnitudes stay by received date.
        // The budgetary cut (which incomes belong to a period) is separate from the cash cut (what is already in the opening balance):
        // an explicit income already received but assigned to a future period still counts there, and never again in cash.
        // Every income carries its effective label: explicit when assigned, otherwise reception month + 1 (IncomePeriodRule; SQL twin below). The amount is the
        // OPERATING income the flows count for it (loans, recoveries and sale proceeds are not operating income and never shift). Cash stays by received date.
        String labelYear = "COALESCE(i.assigned_period_year, EXTRACT(YEAR FROM (date_trunc('month', i.income_date) + interval '1 month'))::int)";
        String labelMonth = "COALESCE(i.assigned_period_month, EXTRACT(MONTH FROM (date_trunc('month', i.income_date) + interval '1 month'))::int)";
        List<Map<String, Object>> explicitIncomes = jdbc.queryForList(
                "SELECT i.income_date, " + labelYear + " AS y, " + labelMonth + " AS m, ev.op AS amount FROM incomes i "
                        + "JOIN (SELECT source_id, SUM(amount) FILTER (WHERE economic_class = 'OPERATING_INCOME') AS op FROM v_financial_events_v4 "
                        + "WHERE account_id = ? AND source_type = 'INCOME' GROUP BY source_id) ev ON ev.source_id = i.id "
                        + "WHERE i.account_id = ? AND i.status = 'ACTIVE' AND ev.op IS NOT NULL AND (i.income_date > ? OR " + labelYear + " >= ?)",
                accountId, accountId, java.sql.Date.valueOf(effectiveAsOf), effectiveAsOf.getYear());
        BigDecimal opening = openingLiquidity(accountId, effectiveAsOf);
        BigDecimal reserved = reservedFunds(accountId);
        List<ForecastPeriod> out = new ArrayList<>();
        Map<Long, BigDecimal> receivableRemaining = new HashMap<>();
        Map<Long, BigDecimal> debtRemaining = new HashMap<>();
        BigDecimal delta = ZERO;
        BigDecimal previousDelta = ZERO;
        boolean unknownComponents = false;
        List<String> globalWarnings = new ArrayList<>();
        for (ResolvedPeriod p : resolved) {
            LocalDate start = p.start();
            LocalDate end = p.end();
            var rows = confirmed.stream().filter(r -> r.date().isAfter(effectiveAsOf) && !r.date().isBefore(start) && !r.date().isAfter(end)).toList();
            var totals = FlowsMath.totals(rows, cutoff != null);
            BigDecimal income = totals.income().total().add(assignedIncomeShift(explicitIncomes, p, effectiveAsOf));
            BigDecimal consumption = totals.consumption().total();
            BigDecimal capital = totals.nonMonetary().withheldPrincipal();
            BigDecimal interest = totals.consumption().financialCost().paid().add(totals.consumption().financialCost().withheld());
            BigDecimal cashIn = totals.cash() == null ? ZERO : totals.cash().netLiquidityChange().max(ZERO);
            BigDecimal cashOut = totals.cash() == null ? ZERO : totals.cash().netLiquidityChange().min(ZERO).abs();
            boolean hasFuture = end.isAfter(effectiveAsOf);
            DebtEstimate debt = futureDebt(accountId, effectiveAsOf, start, end, debtRemaining);
            BigDecimal estCashOut = debt.cashOut;
            BigDecimal estCapital = debt.capital;
            BigDecimal estInterest = debt.interest;
            ReceivableEstimate receivables = futureReceivables(accountId, effectiveAsOf, start, end, receivableRemaining);
            BigDecimal committed = futureCommitments(accountId, start, end);
            BudgetExecution budget = futureBudgetExecution(accountId, p.start(), p.end());
            BigDecimal budgetPlan = budget.planned();
            BigDecimal executed = budget.executed();
            BigDecimal pendingBudget = budget.pending();
            RecurrenceEstimate recurrence = futureRecurrences(accountId, effectiveAsOf, start, end);
            BigDecimal explicitIncome = scenarioIncome(manualIncome, sc, hasFuture, inFactor);
            BigDecimal estimatedIncome = explicitIncome.add(recurrence.income());
            // Contractual debt installments are already scenario-independent. Only explicit
            // assumptions/planned manual budget are scenario-adjusted, and a manual assumption
            // takes precedence over the same account-level plan to avoid double counting.
            BigDecimal plannedBaseOut = manualExpense.signum() > 0 ? manualExpense : pendingBudget;
            BigDecimal budgetCovered = consumeCorrespondingBudget(recurrence.plans(), budget);
            BigDecimal plannedManualOut = plannedBaseOut.add(recurrence.expense().subtract(budgetCovered).max(ZERO));
            BigDecimal estimatedPlannedOut = scenarioOut(plannedManualOut, sc, hasFuture, outFactor);
            BigDecimal estimatedOut = estCashOut.add(estimatedPlannedOut);
            BigDecimal estimatedCashIn = estimatedIncome.add(nullableZero(receivables.cashIn));
            BigDecimal estimatedReceivableCapital = receivables.capital;
            BigDecimal estimatedReceivableInterest = receivables.interest;
            BigDecimal confirmedDelta = cashIn.subtract(cashOut);
            BigDecimal confirmedDeficit = income.subtract(consumption).min(ZERO).abs();
            BigDecimal estimatedConsumption = estimatedPlannedOut.add(nullableZero(estInterest));
            // Capital recovery is a balance-sheet movement, never operating income.
            BigDecimal operatingIn = estimatedIncome.add(nullableZero(estimatedReceivableInterest));
            BigDecimal opDef = operatingIn.subtract(estimatedConsumption).min(ZERO).abs();
            BigDecimal liqDef = opening == null ? null : opening.add(delta).add(confirmedDelta).add(estimatedCashIn).subtract(estimatedOut).min(ZERO).abs();
            previousDelta = delta;
            delta = delta.add(confirmedDelta).add(estimatedCashIn).subtract(estimatedOut);
            ForecastTotals c = totals(income, consumption, capital, interest, cashIn, cashOut, ZERO, ZERO, consumption, confirmedDeficit, opening == null ? null : opening.add(previousDelta).add(confirmedDelta).min(ZERO).abs(), ZERO, ZERO, ZERO, "CONFIRMED");
            ForecastTotals e = totals(estimatedIncome, estimatedConsumption, estCapital, estInterest, estimatedCashIn, estimatedOut, committed, budgetPlan, executed, opDef, liqDef,
                    estimatedReceivableCapital, estimatedReceivableInterest, pendingBudget, "ESTIMATED");
            ForecastTotals u = totals(null, null, null, null,
                    receivables.unknownCashIn,
                    opening == null ? estimatedOut : debt.unknownCashOut,
                    null, null, null, null, null,
                    sum(debt.unknownCapital, receivables.unknownCapital), debt.unknownInterest, null, "UNKNOWN");
            unknownComponents |= debt.hasUnknown || receivables.hasUnknown;
            List<String> periodWarnings = new ArrayList<>();
            periodWarnings.addAll(debt.warnings);
            periodWarnings.addAll(receivables.warnings);
            if (opening == null) periodWarnings.add("OPENING_LIQUIDITY_UNKNOWN_COR05");
            if (budgetCovered.signum() > 0) periodWarnings.add("RECURRENCE_BUDGET_SOURCE_DEDUPLICATED");
            globalWarnings.addAll(periodWarnings);
            Amount close = opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED");
            out.add(new ForecastPeriod(p.label().toString(), start, end, c, e, u,
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(previousDelta), "ESTIMATED"),
                    close, new Amount(reserved, reserved == null ? "UNKNOWN" : "ESTIMATED"),
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta).subtract(reserved), "ESTIMATED"),
                    periodWarnings));
        }
        Amount openingAmount = new Amount(opening, opening == null ? "UNKNOWN" : "CONFIRMED");
        Amount deltaAmount = new Amount(delta, "ESTIMATED");
        boolean complete = opening != null && !unknownComponents;
        List<String> warnings = globalWarnings.stream().distinct().toList();
        return new ForecastViews.ForecastView(accountId, effectiveAsOf, sc, h, type.name(), openingAmount, deltaAmount,
                opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED"), out,
                List.of("INCOME_BASIS=ASSIGNED", "SCENARIO=" + sc, "HORIZON=" + h, "INCOME_FACTOR=" + inFactor, "EXPENSE_FACTOR=" + outFactor,
                        "EXPECTED_INCOME=" + manualIncome, "EXPECTED_EXPENSE=" + manualExpense), warnings, complete ? "COMPLETE" : "PARTIAL");
    }

    /**
     * Budgetary shift of explicitly assigned incomes. Cash and the by-date income only see events after asOf, so:
     * an income received after asOf leaves the window of its date and lands in the period of its label; one already received
     * (on or before asOf) is not in that by-date income, so it only lands in its label period when that period is entirely after asOf.
     * Automatic incomes, cash-in and every other flow are untouched, so with no explicit assignment the result is zero.
     */
    private static BigDecimal assignedIncomeShift(List<Map<String, Object>> explicitIncomes, ResolvedPeriod p, LocalDate asOf) {
        BigDecimal shift = ZERO;
        for (Map<String, Object> row : explicitIncomes) {
            BigDecimal amount = (BigDecimal) row.get("amount");
            LocalDate date = ((java.sql.Date) row.get("income_date")).toLocalDate();
            boolean receivedAfterAsOf = date.isAfter(asOf);
            boolean byLabel = YearMonth.of(((Number) row.get("y")).intValue(), ((Number) row.get("m")).intValue()).equals(p.label());
            boolean byDate = receivedAfterAsOf && !date.isBefore(p.start()) && !date.isAfter(p.end());
            if (byLabel && (receivedAfterAsOf || p.start().isAfter(asOf))) shift = shift.add(amount);
            if (byDate) shift = shift.subtract(amount);
        }
        return shift;
    }

    private static BigDecimal defaultIncomeFactor(String scenario) {
        return switch (scenario) { case "OPTIMISTIC" -> BigDecimal.ONE.add(TEN_PERCENT); case "CONSERVATIVE" -> BigDecimal.ONE.subtract(TEN_PERCENT); default -> BigDecimal.ONE; };
    }

    private static BigDecimal defaultExpenseFactor(String scenario) {
        return switch (scenario) { case "OPTIMISTIC" -> BigDecimal.ONE.subtract(TEN_PERCENT); case "CONSERVATIVE" -> BigDecimal.ONE.add(TEN_PERCENT); default -> BigDecimal.ONE; };
    }

    private static BigDecimal nullableZero(BigDecimal value) { return value == null ? ZERO : value; }
    private static boolean isSameBudgetSource(RecurrencePlan plan, BudgetLine line) {
        return "MANUAL".equals(line.sourceType()) && plan.categoryId() != null && line.coveredCategoryIds() != null && line.coveredCategoryIds().contains(plan.categoryId()) && Objects.equals(plan.participantId(), line.participantId());
    }
    private static BigDecimal consumeCorrespondingBudget(List<RecurrencePlan> plans, BudgetExecution budget) {
        Map<Long, BigDecimal> remaining = new HashMap<>(budget.pendingByLine());
        BigDecimal covered = ZERO;
        for (RecurrencePlan plan : plans) {
            if (!"EXPENSE".equals(plan.kind())) continue;
            BigDecimal toCover = plan.amount();
            for (BudgetLine line : budget.lines()) {
                if (!isSameBudgetSource(plan, line)) continue;
                BigDecimal available = remaining.getOrDefault(line.id(), ZERO);
                BigDecimal used = available.min(toCover);
                covered = covered.add(used); toCover = toCover.subtract(used);
                remaining.put(line.id(), available.subtract(used));
                if (toCover.signum() == 0) break;
            }
        }
        return covered;
    }
    private static BigDecimal sum(BigDecimal left, BigDecimal right) {
        if (left == null) return right;
        if (right == null) return left;
        return left.add(right);
    }

    private static ForecastTotals totals(BigDecimal income, BigDecimal consumption, BigDecimal capital, BigDecimal interest, BigDecimal cashIn, BigDecimal cashOut,
                                         BigDecimal committed, BigDecimal budgetPlan, BigDecimal executed, BigDecimal opDef, BigDecimal liqDef,
                                         BigDecimal receivablesCapital, BigDecimal receivablesInterest, BigDecimal pendingBudget, String ignored) {
        return new ForecastTotals(a(income, ignored), a(consumption, ignored), a(capital, ignored), a(interest, ignored), a(cashIn, ignored), a(cashOut, ignored),
                a(committed, ignored), a(budgetPlan, ignored), a(executed, ignored), a(opDef, ignored), a(liqDef, liqDef == null ? "UNKNOWN" : ignored),
                a(receivablesCapital, receivablesCapital == null ? "UNKNOWN" : ignored), a(receivablesInterest, receivablesInterest == null ? "UNKNOWN" : ignored),
                a(pendingBudget, pendingBudget == null ? "UNKNOWN" : ignored));
    }
    private static Amount a(BigDecimal v, String certainty) { return new Amount(v, v == null ? "UNKNOWN" : certainty); }
    private BigDecimal openingLiquidity(long id, LocalDate asOf) { var snapshot = snapshots.at(id, asOf); return snapshot.liquidityAvailable() ? snapshot.liquidity() : null; }
    private BigDecimal reservedFunds(long id) { return jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM v_fund_balances WHERE account_id=?", BigDecimal.class, id); }
    private BigDecimal futureCommitments(long id, LocalDate from, LocalDate to) { return jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount-realized_amount),0) FROM project_commitments WHERE account_id=? AND status IN ('PLANNED','COMMITTED') AND expected_date BETWEEN ? AND ?", BigDecimal.class, id, from, to); }
    private RecurrenceEstimate futureRecurrences(long accountId, LocalDate asOf, LocalDate from, LocalDate to) {
        List<RecurrencePlan> plans = jdbc.queryForList("SELECT o.amount,r.kind,r.category_id,r.participant_id,o.scheduled_on FROM recurrence_occurrences o JOIN recurrence_rules r ON r.account_id=o.account_id AND r.id=o.rule_id WHERE o.account_id=? AND o.scheduled_on>? AND o.scheduled_on BETWEEN ? AND ? AND o.state IN ('PLANNED','DUE') AND r.state='ACTIVE'", accountId, asOf, from, to)
                .stream().map(row -> new RecurrencePlan((BigDecimal) row.get("amount"), (String) row.get("kind"), (Long) row.get("category_id"), (Long) row.get("participant_id"), row.get("scheduled_on") instanceof java.sql.Date d ? d.toLocalDate() : (LocalDate) row.get("scheduled_on"))).toList();
        BigDecimal income=plans.stream().filter(p -> "INCOME".equals(p.kind())).map(RecurrencePlan::amount).reduce(ZERO,BigDecimal::add);
        BigDecimal expense=plans.stream().filter(p -> "EXPENSE".equals(p.kind())).map(RecurrencePlan::amount).reduce(ZERO,BigDecimal::add);
        return new RecurrenceEstimate(income, expense, plans);
    }
    private BudgetExecution futureBudgetExecution(long accountId, LocalDate periodStart, LocalDate periodEnd) {
        List<BudgetLine> lines = jdbc.query("""
                SELECT sb.id, sb.category_id, sb.category_scope, sb.participant_id,
                       sb.source_type, sb.debt_id, sb.planned_amount
                FROM sub_budgets sb
                JOIN budgets b ON b.account_id=sb.account_id AND b.id=sb.budget_id
                WHERE sb.account_id=? AND b.period_start=? AND b.period_end=? AND sb.status='ACTIVE'
                """, (rs, rowNum) -> new BudgetLine(
                rs.getLong("id"),
                rs.getObject("category_id", Long.class),
                CategoryBudgetScope.valueOf(rs.getString("category_scope")),
                rs.getObject("participant_id", Long.class),
                rs.getString("source_type"),
                rs.getObject("debt_id", Long.class),
                rs.getBigDecimal("planned_amount"),
                categoryCoverage(accountId, rs.getObject("category_id", Long.class), CategoryBudgetScope.valueOf(rs.getString("category_scope")))), accountId, periodStart, periodEnd);
        BigDecimal planned = lines.stream().map(BudgetLine::planned).reduce(ZERO, BigDecimal::add);
        List<BudgetLine> manual = lines.stream().filter(line -> "MANUAL".equals(line.sourceType()) && line.categoryId() != null).toList();
        if (manual.isEmpty()) return new BudgetExecution(planned, ZERO, ZERO, lines, Map.of());

        List<BudgetExpenseExecutionQueryPort.CategoryScopeKey> globalKeys = manual.stream()
                .filter(line -> line.participantId() == null)
                .map(line -> new BudgetExpenseExecutionQueryPort.CategoryScopeKey(line.categoryId(), line.scope()))
                .distinct().toList();
        List<BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey> participantKeys = manual.stream()
                .filter(line -> line.participantId() != null)
                .map(line -> new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(line.categoryId(), line.participantId(), line.scope()))
                .distinct().toList();
        Map<Long, BigDecimal> global = globalKeys.isEmpty() ? Map.of()
                : budgetExecution.sumManualExecutionByCategoryScope(accountId, periodStart, periodEnd, globalKeys);
        Map<BudgetExpenseExecutionQueryPort.CategoryParticipantKey, BigDecimal> assigned = participantKeys.isEmpty() ? Map.of()
                : budgetExecution.sumManualExecutionByCategoryParticipantScope(accountId, periodStart, periodEnd, participantKeys);

        Map<Long, BigDecimal> allocated = new HashMap<>();
        manual.stream().collect(java.util.stream.Collectors.groupingBy(line -> new BudgetExecutionKey(line.categoryId(), line.participantId())))
                .forEach((key, group) -> {
                    BigDecimal effective = key.participantId() == null
                            ? global.getOrDefault(key.categoryId(), ZERO)
                            : assigned.getOrDefault(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(), key.participantId()), ZERO);
                    allocateExecution(group, effective).forEach(allocated::put);
                });
        BigDecimal executed = allocated.values().stream().reduce(ZERO, BigDecimal::add);
        BigDecimal pending = manual.stream()
                .map(line -> line.planned().subtract(allocated.getOrDefault(line.id(), ZERO)).max(ZERO))
                .reduce(ZERO, BigDecimal::add);
        Map<Long, BigDecimal> pendingByLine = new HashMap<>();
        for (BudgetLine line : manual) pendingByLine.put(line.id(), line.planned().subtract(allocated.getOrDefault(line.id(), ZERO)).max(ZERO));
        return new BudgetExecution(planned, executed, pending, lines, pendingByLine);
    }

    private Map<Long, BigDecimal> allocateExecution(List<BudgetLine> lines, BigDecimal effective) {
        if (lines.isEmpty() || effective.signum() == 0) return Map.of();
        List<BudgetLine> ordered = new ArrayList<>(lines);
        ordered.sort(java.util.Comparator.comparing(BudgetLine::id));
        BigDecimal totalPlanned = ordered.stream().map(BudgetLine::planned).reduce(ZERO, BigDecimal::add);
        if (ordered.size() == 1) return Map.of(ordered.getFirst().id(), effective);
        Map<Long, BigDecimal> result = new HashMap<>();
        BigDecimal assigned = ZERO.setScale(2);
        for (int i = 0; i < ordered.size(); i++) {
            BigDecimal amount = i == ordered.size() - 1 ? effective.subtract(assigned)
                    : effective.multiply(ordered.get(i).planned()).divide(totalPlanned, 2, RoundingMode.HALF_UP);
            result.put(ordered.get(i).id(), amount);
            assigned = assigned.add(amount);
        }
        return result;
    }
    private BigDecimal scenarioIncome(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private BigDecimal scenarioOut(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private DebtEstimate futureDebt(long id, LocalDate asOf, LocalDate from, LocalDate to, Map<Long, BigDecimal> remainingByDebt) {
        BigDecimal[] out = {ZERO, ZERO, ZERO, ZERO, ZERO, ZERO};
        boolean[] unknown = {false}; List<String> warnings = new ArrayList<>();
        jdbc.query("SELECT d.id,installment_amount,installment_count,start_date,repayment_mode,periodic_interest_rate,remaining_amount FROM debts d WHERE d.account_id=? AND d.state='ACTIVE' AND d.remaining_amount>0 AND (d.installment_amount IS NOT NULL OR d.repayment_mode='INTEREST_ONLY')", rs -> {
            long debtId = rs.getLong(1); BigDecimal amount = rs.getBigDecimal(2); int count = rs.getInt(3); LocalDate start = rs.getObject(4, LocalDate.class); String mode = rs.getString(5); BigDecimal rate = rs.getBigDecimal(6); BigDecimal remaining = remainingByDebt.get(debtId);
            if (remaining == null) { remaining = rs.getBigDecimal(7); remainingByDebt.put(debtId, remaining); }
            List<DebtPaymentEvidence> payments = jdbc.query("SELECT payment_date, payment_type, amount, cashflow_treatment FROM debt_payments WHERE account_id=? AND debt_id=? AND status='ACTIVE'",
                    (paymentRs, rowNum) -> new DebtPaymentEvidence(paymentRs.getObject("payment_date", LocalDate.class), paymentRs.getString("payment_type"), paymentRs.getBigDecimal("amount"), paymentRs.getString("cashflow_treatment")), id, debtId);
            int paymentCount = payments.size();
            int withheldCount = (int) payments.stream().filter(payment -> "ALREADY_WITHHELD".equals(payment.cashflowTreatment())).count();
            boolean withheld = paymentCount > 0 && withheldCount == paymentCount;
            boolean treatmentUnknown = paymentCount == 0 || (withheldCount > 0 && withheldCount < paymentCount);
            if (treatmentUnknown) { unknown[0] = true; warnings.add("DEBT_CASHFLOW_TREATMENT_UNKNOWN"); }
            if ("INTEREST_ONLY".equals(mode)) {
                if (rate == null) { unknown[0] = true; warnings.add("INTEREST_ONLY_RATE_UNKNOWN"); return; }
                LocalDate d = start;
                while (d.isBefore(from)) d = d.plusMonths(1);
                while (!d.isAfter(to)) {
                    if (d.isAfter(asOf) && jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE account_id=? AND debt_id=? AND payment_date=? AND status='ACTIVE'", Integer.class, id, debtId, d) == 0) {
                        BigDecimal interest = remaining.multiply(rate).setScale(2, RoundingMode.HALF_UP);
                        out[2] = out[2].add(interest);
                        if (withheld) { /* economic cost remains, but no cash leaves */ }
                        else { out[0] = out[0].add(interest); if (treatmentUnknown) out[3] = out[3].add(interest); }
                    }
                    d = d.plusMonths(1);
                }
                return;
            }
            if (count <= 0 || amount == null) return;
            if (remainingByDebt.getOrDefault(-debtId, ZERO).compareTo(ZERO) < 0) return;
            Map<LocalDate, BigDecimal> scheduledPaymentTotals = new HashMap<>();
            Map<LocalDate, Boolean> scheduledPaymentTypes = new HashMap<>();
            boolean scheduleUncertain = false;
            for (DebtPaymentEvidence payment : payments) {
                int months = (int) java.time.temporal.ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(payment.paymentDate()));
                boolean scheduledDate = months >= 0 && months < count && start.plusMonths(months).equals(payment.paymentDate());
                if (!scheduledDate) {
                    scheduleUncertain = true;
                    continue;
                }
                scheduledPaymentTotals.merge(payment.paymentDate(), payment.amount(), BigDecimal::add);
                scheduledPaymentTypes.merge(payment.paymentDate(), "INSTALLMENT".equals(payment.paymentType()), Boolean::logicalAnd);
            }
            for (Map.Entry<LocalDate, BigDecimal> payment : scheduledPaymentTotals.entrySet()) {
                if (!Boolean.TRUE.equals(scheduledPaymentTypes.get(payment.getKey())) || payment.getValue().compareTo(amount) != 0) {
                    scheduleUncertain = true;
                }
            }
            if (scheduleUncertain) {
                unknown[0] = true;
                warnings.add("DEBT_PENDING_SCHEDULE_UNKNOWN");
                out[4] = out[4].add(remaining);
                if (!withheld) out[3] = out[3].add(remaining);
                remainingByDebt.put(-debtId, BigDecimal.valueOf(-1));
                return;
            }
            int completedScheduledPayments = scheduledPaymentTotals.size();
            int scheduledRemaining = remainingByDebt.containsKey(-debtId) ? remainingByDebt.get(-debtId).intValue() : Math.max(0, count - completedScheduledPayments);
            remainingByDebt.put(-debtId, BigDecimal.valueOf(scheduledRemaining));
            boolean unknownCapitalReported = false;
            for (int i=0;i<count;i++) { LocalDate d=start.plusMonths(i); if (d.isAfter(asOf) && !d.isBefore(from) && !d.isAfter(to)
                    && !scheduledPaymentTotals.containsKey(d)) {
                if (scheduledRemaining <= 0) break;
                BigDecimal projectedInstallment = amount;
                if (!withheld) { out[0]=out[0].add(projectedInstallment); if (treatmentUnknown) out[3] = out[3].add(projectedInstallment); }
                // Standard installment schedules do not state a capital/interest split.
                if (!unknownCapitalReported) { out[4] = out[4].add(remaining); unknownCapitalReported = true; }
                scheduledRemaining--;
                remainingByDebt.put(-debtId, BigDecimal.valueOf(scheduledRemaining));
                unknown[0] = true;
                warnings.add("DEBT_CAPITAL_INTEREST_UNKNOWN");
            }}
        }, id);
        return new DebtEstimate(out[0], null, out[2], out[4], null, out[3], unknown[0], warnings);
    }

    private ReceivableEstimate futureReceivables(long id, LocalDate asOf, LocalDate from, LocalDate to, Map<Long, BigDecimal> remainingByReceivable) {
        BigDecimal[] totals = {ZERO, ZERO, ZERO, ZERO, ZERO}; boolean[] unknown = {false};
        jdbc.query("SELECT r.id,r.principal_outstanding,t.schedule_kind,t.agreed_installment_count,t.installment_amount,t.interest_policy,t.stated_periodic_rate,t.effective_on FROM receivables r LEFT JOIN LATERAL (SELECT * FROM receivable_terms rt WHERE rt.account_id=r.account_id AND rt.receivable_id=r.id AND rt.status='ACTIVE' ORDER BY rt.logical_position DESC LIMIT 1) t ON TRUE WHERE r.account_id=? AND r.state='ACTIVE'", rs -> {
            long receivableId = rs.getLong(1); BigDecimal outstanding = rs.getBigDecimal(2); BigDecimal remaining = remainingByReceivable.computeIfAbsent(receivableId, ignored -> outstanding); String kind = rs.getString(3); int count = rs.getInt(4); BigDecimal amount = rs.getBigDecimal(5); String policy = rs.getString(6); BigDecimal rate = rs.getBigDecimal(7); LocalDate effective = rs.getObject(8, LocalDate.class);
            if (!"FIXED_INSTALLMENTS".equals(kind) || amount == null || effective == null) {
                unknown[0] = true;
                BigDecimal unknownAmount = remaining.max(ZERO);
                totals[3] = totals[3].add(unknownAmount);
                totals[4] = totals[4].add(unknownAmount);
                remainingByReceivable.put(receivableId, ZERO);
                return;
            }
            for (int i=0;i<count;i++) { LocalDate d=effective.plusMonths(i); if (d.isAfter(asOf) && !d.isBefore(from) && !d.isAfter(to)
                    && jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE account_id=? AND receivable_id=? AND movement_type='COLLECTION' AND status='ACTIVE' AND movement_date=?", Integer.class, id, receivableId, d) == 0) {
                BigDecimal interest = "STATED_RATE".equals(policy) && rate != null ? remaining.multiply(rate).setScale(2, RoundingMode.HALF_UP).min(amount) : ("NONE".equals(policy) ? ZERO : null);
                if (interest == null) { unknown[0]=true; totals[3] = totals[3].add(remaining); totals[4] = totals[4].add(amount); continue; }
                BigDecimal capital = amount.subtract(interest).max(ZERO).min(remaining);
                BigDecimal projectedCapital = capital;
                BigDecimal projectedInterest = interest;
                BigDecimal projectedCash = projectedCapital.add(projectedInterest);
                totals[0]=totals[0].add(projectedCash); totals[1]=totals[1].add(projectedCapital); totals[2]=totals[2].add(projectedInterest);
                remaining = remaining.subtract(projectedCapital).max(ZERO);
                remainingByReceivable.put(receivableId, remaining);
            }
        }}, id);
        return new ReceivableEstimate(totals[0], unknown[0] ? null : totals[1], unknown[0] ? null : totals[2], totals[3], totals[4], unknown[0] ? List.of("RECEIVABLE_SCHEDULE_PARTIAL") : List.of(), unknown[0]);
    }

    private Set<Long> categoryCoverage(long accountId, Long categoryId, CategoryBudgetScope scope) {
        if (categoryId == null) return Set.of();
        if (scope == CategoryBudgetScope.EXACT) return Set.of(categoryId);
        return jdbc.queryForList("SELECT id FROM categories WHERE account_id=? AND (id=? OR parent_category_id=?)", Long.class, accountId, categoryId, categoryId)
                .stream().collect(Collectors.toSet());
    }
    record BudgetLine(long id, Long categoryId, CategoryBudgetScope scope, Long participantId, String sourceType, Long debtId, BigDecimal planned, Set<Long> coveredCategoryIds) {
        BudgetLine(long id, Long categoryId, CategoryBudgetScope scope, Long participantId, String sourceType, Long debtId, BigDecimal planned) {
            this(id, categoryId, scope, participantId, sourceType, debtId, planned, categoryId == null ? Set.of() : Set.of(categoryId));
        }
    }
    private record BudgetExecutionKey(Long categoryId, Long participantId) {}
    private record BudgetExecution(BigDecimal planned, BigDecimal executed, BigDecimal pending, List<BudgetLine> lines, Map<Long, BigDecimal> pendingByLine) {}
    private record DebtPaymentEvidence(LocalDate paymentDate, String paymentType, BigDecimal amount, String cashflowTreatment) {}
    private record DebtEstimate(BigDecimal cashOut, BigDecimal capital, BigDecimal interest, BigDecimal unknownCapital, BigDecimal unknownInterest, BigDecimal unknownCashOut, boolean hasUnknown, List<String> warnings) {}
    private record ReceivableEstimate(BigDecimal cashIn, BigDecimal capital, BigDecimal interest, BigDecimal unknownCapital, BigDecimal unknownCashIn, List<String> warnings, boolean hasUnknown) {}
    private record RecurrencePlan(BigDecimal amount, String kind, Long categoryId, Long participantId, LocalDate scheduledOn) {}
    private record RecurrenceEstimate(BigDecimal income, BigDecimal expense, List<RecurrencePlan> plans) {}
}
