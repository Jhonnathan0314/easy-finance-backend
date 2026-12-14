package com.easyfinance.forecasts.application.usecase;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import com.easyfinance.financialflows.application.service.FlowsMath;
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
import java.util.List;
import java.util.Map;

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

    public ForecastUseCase(LiquidityContext ctx, JdbcTemplate jdbc, FinancialFlowsRepositoryPort events,
                           LiquiditySnapshotService snapshots, PeriodResolutionService periods) {
        this.ctx = ctx; this.jdbc = jdbc; this.events = events; this.snapshots = snapshots; this.periods = periods;
    }

    @Transactional(readOnly = true)
    public ForecastViews.ForecastView forecast(long accountId, String scenario, Integer horizon, PeriodType periodType, Integer cycleStartDay, LocalDate asOf,
                                               BigDecimal incomeFactor, BigDecimal expenseFactor, BigDecimal expectedIncome, BigDecimal expectedExpense) {
        ctx.reader(accountId);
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
        BigDecimal opening = openingLiquidity(accountId, effectiveAsOf);
        BigDecimal reserved = reservedFunds(accountId);
        List<ForecastPeriod> out = new ArrayList<>();
        BigDecimal delta = ZERO;
        BigDecimal previousDelta = ZERO;
        BigDecimal unknownReceivableCapital = receivablePrincipal(accountId);
        for (ResolvedPeriod p : resolved) {
            LocalDate start = p.start();
            LocalDate end = p.end();
            var rows = confirmed.stream().filter(r -> r.date().isAfter(effectiveAsOf) && !r.date().isBefore(start) && !r.date().isAfter(end)).toList();
            var totals = FlowsMath.totals(rows, cutoff != null);
            BigDecimal income = totals.income().total();
            BigDecimal consumption = totals.consumption().total();
            BigDecimal capital = totals.nonMonetary().withheldPrincipal();
            BigDecimal interest = totals.consumption().financialCost().paid().add(totals.consumption().financialCost().withheld());
            BigDecimal cashIn = totals.cash() == null ? ZERO : totals.cash().netLiquidityChange().max(ZERO);
            BigDecimal cashOut = totals.cash() == null ? ZERO : totals.cash().netLiquidityChange().min(ZERO).abs();
            boolean future = end.isAfter(effectiveAsOf);
            boolean hasFuture = future && end.isAfter(effectiveAsOf);
            DebtEstimate debt = futureDebt(accountId, effectiveAsOf, start, end);
            BigDecimal estCashOut = debt.cashOut;
            BigDecimal estCapital = debt.capital;
            BigDecimal estInterest = debt.interest;
            ReceivableEstimate receivables = futureReceivables(accountId, effectiveAsOf, start, end);
            BigDecimal committed = futureCommitments(accountId, start, end);
            BigDecimal budgetPlan = futureBudgetPlan(accountId, p.label());
            BigDecimal executed = futureBudgetExecution(accountId, p.label());
            BigDecimal estimatedIncome = scenarioIncome(manualIncome, sc, hasFuture, inFactor);
            BigDecimal estimatedOut = scenarioOut(estCashOut.add(manualExpense), sc, hasFuture, outFactor);
            BigDecimal estimatedCashIn = scenarioIn(receivables.cashIn, sc, hasFuture, inFactor);
            BigDecimal estimatedReceivableCapital = scenarioIn(receivables.capital, sc, hasFuture, inFactor);
            BigDecimal estimatedReceivableInterest = scenarioIn(receivables.interest, sc, hasFuture, inFactor);
            BigDecimal confirmedDelta = cashIn.subtract(cashOut);
            BigDecimal confirmedDeficit = income.subtract(consumption).min(ZERO).abs();
            BigDecimal estimatedConsumption = scenarioOut(manualExpense, sc, hasFuture, outFactor).add(nullableZero(estInterest));
            BigDecimal opDef = estimatedIncome.add(nullableZero(estimatedCashIn)).subtract(estimatedConsumption).min(ZERO).abs();
            BigDecimal liqDef = opening == null ? null : opening.add(delta).add(confirmedDelta).add(estimatedIncome).add(nullableZero(estimatedCashIn)).subtract(estimatedOut).min(ZERO).abs();
            previousDelta = delta;
            delta = delta.add(confirmedDelta).add(estimatedIncome).add(nullableZero(estimatedCashIn)).subtract(estimatedOut);
            ForecastTotals c = totals(income, consumption, capital, interest, cashIn, cashOut, ZERO, ZERO, consumption, confirmedDeficit, opening == null ? null : opening.add(previousDelta).add(confirmedDelta).min(ZERO).abs(), ZERO, ZERO, "CONFIRMED");
            ForecastTotals e = totals(estimatedIncome, estimatedConsumption, estCapital, estInterest, estimatedCashIn, estimatedOut, committed, budgetPlan, executed, opDef, liqDef,
                    estimatedReceivableCapital, estimatedReceivableInterest, "ESTIMATED");
            ForecastTotals u = totals(null, null, null, null, null, null, null, null, null, null,
                    opening == null ? estimatedOut : null, p.equals(resolved.get(0)) ? unknownReceivableCapital : null, null, "UNKNOWN");
            Amount close = opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED");
            out.add(new ForecastPeriod(p.label().toString(), start, end, c, e, u,
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(previousDelta), "ESTIMATED"),
                    close, new Amount(reserved, reserved == null ? "UNKNOWN" : "ESTIMATED"),
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta).subtract(reserved), "ESTIMATED"),
                    opening == null ? List.of("OPENING_LIQUIDITY_UNKNOWN_COR05") : receivables.warnings));
        }
        Amount openingAmount = new Amount(opening, opening == null ? "UNKNOWN" : "CONFIRMED");
        Amount deltaAmount = new Amount(delta, "ESTIMATED");
        return new ForecastViews.ForecastView(accountId, effectiveAsOf, sc, h, type.name(), openingAmount, deltaAmount,
                opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED"), out,
                List.of("SCENARIO=" + sc, "HORIZON=" + h, "INCOME_FACTOR=" + inFactor, "EXPENSE_FACTOR=" + outFactor,
                        "EXPECTED_INCOME=" + manualIncome, "EXPECTED_EXPENSE=" + manualExpense), opening == null ? List.of("OPENING_LIQUIDITY_UNKNOWN_COR05") : List.of(), opening == null ? "PARTIAL" : "COMPLETE");
    }

    private static BigDecimal defaultIncomeFactor(String scenario) {
        return switch (scenario) { case "OPTIMISTIC" -> BigDecimal.ONE.add(TEN_PERCENT); case "CONSERVATIVE" -> BigDecimal.ONE.subtract(TEN_PERCENT); default -> BigDecimal.ONE; };
    }

    private static BigDecimal defaultExpenseFactor(String scenario) {
        return switch (scenario) { case "OPTIMISTIC" -> BigDecimal.ONE.subtract(TEN_PERCENT); case "CONSERVATIVE" -> BigDecimal.ONE.add(TEN_PERCENT); default -> BigDecimal.ONE; };
    }

    private static BigDecimal nullableZero(BigDecimal value) { return value == null ? ZERO : value; }

    private static ForecastTotals totals(BigDecimal income, BigDecimal consumption, BigDecimal capital, BigDecimal interest, BigDecimal cashIn, BigDecimal cashOut,
                                         BigDecimal committed, BigDecimal budgetPlan, BigDecimal executed, BigDecimal opDef, BigDecimal liqDef,
                                         BigDecimal receivablesCapital, BigDecimal receivablesInterest, String ignored) {
        return new ForecastTotals(a(income, ignored), a(consumption, ignored), a(capital, ignored), a(interest, ignored), a(cashIn, ignored), a(cashOut, ignored),
                a(committed, ignored), a(budgetPlan, ignored), a(executed, ignored), a(opDef, ignored), a(liqDef, liqDef == null ? "UNKNOWN" : ignored),
                a(receivablesCapital, receivablesCapital == null ? "UNKNOWN" : ignored), a(receivablesInterest, receivablesInterest == null ? "UNKNOWN" : ignored));
    }
    private static Amount a(BigDecimal v, String certainty) { return new Amount(v, v == null ? "UNKNOWN" : certainty); }
    private BigDecimal openingLiquidity(long id, LocalDate asOf) { var snapshot = snapshots.at(id, asOf); return snapshot.liquidityAvailable() ? snapshot.liquidity() : null; }
    private BigDecimal reservedFunds(long id) { return jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM v_fund_balances WHERE account_id=?", BigDecimal.class, id); }
    private BigDecimal receivablePrincipal(long id) { return jdbc.queryForObject("SELECT COALESCE(SUM(principal_outstanding),0) FROM receivables WHERE account_id=? AND state='ACTIVE'", BigDecimal.class, id); }
    private BigDecimal futureCommitments(long id, LocalDate from, LocalDate to) { return jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount-realized_amount),0) FROM project_commitments WHERE account_id=? AND status IN ('PLANNED','COMMITTED') AND expected_date BETWEEN ? AND ?", BigDecimal.class, id, from, to); }
    private BigDecimal futureBudgetPlan(long id, YearMonth label) { return jdbc.queryForObject("SELECT COALESCE(SUM(sb.planned_amount),0) FROM sub_budgets sb JOIN budgets b ON b.account_id=sb.account_id AND b.id=sb.budget_id WHERE sb.account_id=? AND b.year=? AND b.month=? AND sb.status='ACTIVE'", BigDecimal.class, id, label.getYear(), label.getMonthValue()); }
    private BigDecimal futureBudgetExecution(long id, YearMonth label) { return jdbc.queryForObject("SELECT COALESCE(SUM(sb.spent_amount),0) FROM sub_budgets sb JOIN budgets b ON b.account_id=sb.account_id AND b.id=sb.budget_id WHERE sb.account_id=? AND b.year=? AND b.month=? AND sb.status='ACTIVE'", BigDecimal.class, id, label.getYear(), label.getMonthValue()); }
    private BigDecimal scenarioIncome(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private BigDecimal scenarioOut(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private BigDecimal scenarioIn(BigDecimal v, String sc, boolean future, BigDecimal factor) { return v == null || !future ? (v == null ? null : ZERO) : v.multiply(factor); }
    private DebtEstimate futureDebt(long id, LocalDate asOf, LocalDate from, LocalDate to) {
        BigDecimal[] out = {ZERO, ZERO, ZERO}; boolean[] unknown = {false};
        jdbc.query("SELECT d.id,installment_amount,installment_count,start_date,repayment_mode,periodic_interest_rate,remaining_amount FROM debts d WHERE d.account_id=? AND d.state='ACTIVE' AND (d.installment_amount IS NOT NULL OR d.repayment_mode='INTEREST_ONLY')", rs -> {
            long debtId = rs.getLong(1); BigDecimal amount = rs.getBigDecimal(2); int count = rs.getInt(3); LocalDate start = rs.getObject(4, LocalDate.class); String mode = rs.getString(5); BigDecimal rate = rs.getBigDecimal(6); BigDecimal remaining = rs.getBigDecimal(7);
            int occurrences = count == 0 ? 120 : count;
            for (int i=0;i<occurrences;i++) { LocalDate d=start.plusMonths(i); if (d.isAfter(asOf) && !d.isBefore(from) && !d.isAfter(to)
                    && jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE account_id=? AND debt_id=? AND payment_date=? AND status='ACTIVE'", Integer.class, id, debtId, d) == 0) {
                if ("INTEREST_ONLY".equals(mode) && rate != null) { BigDecimal interest = remaining.multiply(rate).setScale(2, RoundingMode.HALF_UP); out[0]=out[0].add(interest); out[2]=out[2].add(interest); }
                else if (amount != null) { out[0]=out[0].add(amount); unknown[0] = true; }
            }
        }}, id);
        return new DebtEstimate(out[0], unknown[0] ? null : out[1], unknown[0] ? null : out[2]);
    }

    private ReceivableEstimate futureReceivables(long id, LocalDate asOf, LocalDate from, LocalDate to) {
        BigDecimal[] totals = {ZERO, ZERO, ZERO}; boolean[] unknown = {false};
        jdbc.query("SELECT r.id,r.principal_outstanding,t.schedule_kind,t.agreed_installment_count,t.installment_amount,t.interest_policy,t.stated_periodic_rate,t.effective_on FROM receivables r LEFT JOIN LATERAL (SELECT * FROM receivable_terms rt WHERE rt.account_id=r.account_id AND rt.receivable_id=r.id AND rt.status='ACTIVE' ORDER BY rt.logical_position DESC LIMIT 1) t ON TRUE WHERE r.account_id=? AND r.state='ACTIVE'", rs -> {
            long receivableId = rs.getLong(1); BigDecimal outstanding = rs.getBigDecimal(2); String kind = rs.getString(3); int count = rs.getInt(4); BigDecimal amount = rs.getBigDecimal(5); String policy = rs.getString(6); BigDecimal rate = rs.getBigDecimal(7); LocalDate effective = rs.getObject(8, LocalDate.class);
            if (!"FIXED_INSTALLMENTS".equals(kind) || amount == null || effective == null) { unknown[0] = true; return; }
            for (int i=0;i<count;i++) { LocalDate d=effective.plusMonths(i); if (d.isAfter(asOf) && !d.isBefore(from) && !d.isAfter(to)
                    && jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE account_id=? AND receivable_id=? AND movement_type='COLLECTION' AND status='ACTIVE' AND movement_date=?", Integer.class, id, receivableId, d) == 0) {
                BigDecimal interest = "STATED_RATE".equals(policy) && rate != null ? outstanding.multiply(rate).setScale(2, RoundingMode.HALF_UP).min(amount) : ("NONE".equals(policy) ? ZERO : null);
                BigDecimal capital = interest == null ? null : amount.subtract(interest).max(ZERO).min(outstanding);
                totals[0]=totals[0].add(amount); if (capital == null) unknown[0]=true; else { totals[1]=totals[1].add(capital); totals[2]=totals[2].add(interest); }
            }
        }}, id);
        return new ReceivableEstimate(totals[0], unknown[0] ? null : totals[1], unknown[0] ? null : totals[2], unknown[0] ? List.of("RECEIVABLE_SCHEDULE_PARTIAL") : List.of());
    }

    private record DebtEstimate(BigDecimal cashOut, BigDecimal capital, BigDecimal interest) {}
    private record ReceivableEstimate(BigDecimal cashIn, BigDecimal capital, BigDecimal interest, List<String> warnings) {}
}
