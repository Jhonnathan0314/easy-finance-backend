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

/** EF-17 read-only, stateless projection. It never inserts or updates a financial record. */
@Service
public class ForecastUseCase {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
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
        BigDecimal inFactor = incomeFactor == null ? BigDecimal.ONE : incomeFactor;
        BigDecimal outFactor = expenseFactor == null ? BigDecimal.ONE : expenseFactor;
        BigDecimal manualIncome = expectedIncome == null ? ZERO : expectedIncome;
        BigDecimal manualExpense = expectedExpense == null ? ZERO : expectedExpense;
        if (manualIncome.signum() < 0 || manualExpense.signum() < 0) throw new BusinessRuleViolationException("FORECAST_ASSUMPTION_INVALID", "expected amounts cannot be negative.");
        if (inFactor.signum() <= 0 || outFactor.signum() <= 0 || inFactor.compareTo(new BigDecimal("10")) > 0 || outFactor.compareTo(new BigDecimal("10")) > 0)
            throw new BusinessRuleViolationException("FORECAST_ASSUMPTION_INVALID", "scenario factors must be greater than zero and at most 10.");
        PeriodType type = periodType == null ? PeriodType.FINANCIAL_CYCLE : periodType;
        var resolver = periods.resolver(accountId, type, cycleStartDay);
        YearMonth first = resolver.labelOf(effectiveAsOf);
        List<ResolvedPeriod> resolved = resolver.range(first, first.plusMonths(h - 1L));
        LocalDate queryFrom = resolved.get(0).start();
        LocalDate queryTo = effectiveAsOf.isBefore(resolved.get(resolved.size() - 1).end()) ? effectiveAsOf : resolved.get(resolved.size() - 1).end();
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
            var rows = confirmed.stream().filter(r -> !r.date().isBefore(start) && !r.date().isAfter(end)).toList();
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
            BigDecimal committed = futureCommitments(accountId, start, end);
            BigDecimal budgetPlan = futureBudgetPlan(accountId, p.label());
            BigDecimal estimatedIncome = scenarioIncome(manualIncome, sc, hasFuture, inFactor);
            BigDecimal estimatedOut = scenarioOut(estCashOut.add(manualExpense), sc, hasFuture, outFactor);
            BigDecimal confirmedDelta = cashIn.subtract(cashOut);
            BigDecimal confirmedDeficit = income.subtract(consumption).min(ZERO).abs();
            BigDecimal opDef = estimatedIncome.subtract(estimatedOut.add(committed)).min(ZERO).abs();
            BigDecimal liqDef = opening == null ? null : opening.add(delta).add(confirmedDelta).add(estimatedIncome).subtract(estimatedOut).min(ZERO).abs();
            previousDelta = delta;
            delta = delta.add(confirmedDelta).add(estimatedIncome).subtract(estimatedOut);
            ForecastTotals c = totals(income, consumption, capital, interest, cashIn, cashOut, ZERO, ZERO, consumption, confirmedDeficit, opening == null ? null : opening.add(previousDelta).add(confirmedDelta).min(ZERO).abs(), ZERO, ZERO, "CONFIRMED");
            ForecastTotals e = totals(estimatedIncome, ZERO, estCapital, estInterest, ZERO, estimatedOut, committed, budgetPlan, ZERO, opDef, liqDef, ZERO, ZERO, "ESTIMATED");
            ForecastTotals u = totals(null, null, null, null, null, null, null, null, null, null,
                    opening == null ? estimatedOut : null, p.equals(resolved.get(0)) ? unknownReceivableCapital : null, null, "UNKNOWN");
            Amount close = opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED");
            out.add(new ForecastPeriod(p.label().toString(), start, end, c, e, u,
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(previousDelta), "ESTIMATED"),
                    close, new Amount(reserved, reserved == null ? "UNKNOWN" : "ESTIMATED"),
                    opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta).subtract(reserved), "ESTIMATED"),
                    opening == null ? List.of("OPENING_LIQUIDITY_UNKNOWN_COR05") : List.of()));
        }
        Amount openingAmount = new Amount(opening, opening == null ? "UNKNOWN" : "CONFIRMED");
        Amount deltaAmount = new Amount(delta, "ESTIMATED");
        return new ForecastViews.ForecastView(accountId, effectiveAsOf, sc, h, type.name(), openingAmount, deltaAmount,
                opening == null ? new Amount(null, "UNKNOWN") : new Amount(opening.add(delta), "ESTIMATED"), out,
                List.of("SCENARIO=" + sc, "HORIZON=" + h, "INCOME_FACTOR=" + inFactor, "EXPENSE_FACTOR=" + outFactor,
                        "EXPECTED_INCOME=" + manualIncome, "EXPECTED_EXPENSE=" + manualExpense), opening == null ? List.of("OPENING_LIQUIDITY_UNKNOWN_COR05") : List.of(), opening == null ? "PARTIAL" : "COMPLETE");
    }

    private static ForecastTotals totals(BigDecimal income, BigDecimal consumption, BigDecimal capital, BigDecimal interest, BigDecimal cashIn, BigDecimal cashOut,
                                         BigDecimal committed, BigDecimal budgetPlan, BigDecimal executed, BigDecimal opDef, BigDecimal liqDef,
                                         BigDecimal receivablesCapital, BigDecimal receivablesInterest, String ignored) {
        return new ForecastTotals(a(income, ignored), a(consumption, ignored), a(capital, ignored), a(interest, ignored), a(cashIn, ignored), a(cashOut, ignored),
                a(committed, ignored), a(budgetPlan, ignored), a(executed, ignored), a(opDef, ignored), a(liqDef, liqDef == null ? "UNKNOWN" : ignored),
                a(receivablesCapital, receivablesCapital == null ? "UNKNOWN" : ignored), a(receivablesInterest, receivablesInterest == null ? "UNKNOWN" : ignored));
    }
    private static Amount a(BigDecimal v, String certainty) { return new Amount(v, v == null ? "UNKNOWN" : certainty); }
    private BigDecimal openingLiquidity(long id, LocalDate asOf) { return snapshots.at(id, asOf).liquidityAvailable() ? snapshots.at(id, asOf).liquidity() : null; }
    private BigDecimal reservedFunds(long id) { return jdbc.queryForObject("SELECT COALESCE(SUM(balance),0) FROM v_fund_balances WHERE account_id=?", BigDecimal.class, id); }
    private BigDecimal receivablePrincipal(long id) { return jdbc.queryForObject("SELECT COALESCE(SUM(principal_outstanding),0) FROM receivables WHERE account_id=? AND state='ACTIVE'", BigDecimal.class, id); }
    private BigDecimal futureCommitments(long id, LocalDate from, LocalDate to) { return jdbc.queryForObject("SELECT COALESCE(SUM(expected_amount-realized_amount),0) FROM project_commitments WHERE account_id=? AND status IN ('PLANNED','COMMITTED') AND expected_date BETWEEN ? AND ?", BigDecimal.class, id, from, to); }
    private BigDecimal futureBudgetPlan(long id, YearMonth label) { return jdbc.queryForObject("SELECT COALESCE(SUM(sb.planned_amount),0) FROM sub_budgets sb JOIN budgets b ON b.account_id=sb.account_id AND b.id=sb.budget_id WHERE sb.account_id=? AND b.year=? AND b.month=? AND sb.status='ACTIVE'", BigDecimal.class, id, label.getYear(), label.getMonthValue()); }
    private BigDecimal scenarioIncome(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private BigDecimal scenarioOut(BigDecimal v, String sc, boolean future, BigDecimal factor) { return future ? v.multiply(factor) : ZERO; }
    private DebtEstimate futureDebt(long id, LocalDate asOf, LocalDate from, LocalDate to) {
        BigDecimal[] out = {ZERO, ZERO, ZERO};
        jdbc.query("SELECT installment_amount,installment_count,start_date,repayment_mode,periodic_interest_rate,remaining_amount FROM debts WHERE account_id=? AND state='ACTIVE' AND installment_amount IS NOT NULL", rs -> {
            BigDecimal amount = rs.getBigDecimal(1); int count = rs.getInt(2); LocalDate start = rs.getObject(3, LocalDate.class); String mode = rs.getString(4); BigDecimal rate = rs.getBigDecimal(5); BigDecimal remaining = rs.getBigDecimal(6);
            for (int i=0;i<count;i++) { LocalDate d=start.plusMonths(i); if (d.isAfter(asOf) && !d.isBefore(from) && !d.isAfter(to)) { out[0]=out[0].add(amount); if ("INTEREST_ONLY".equals(mode) && rate != null) out[2]=out[2].add(remaining.multiply(rate).setScale(2, RoundingMode.HALF_UP)); else out[1]=out[1].add(amount); } }
        }, id);
        return new DebtEstimate(out[0], out[1], out[2]);
    }
    private record DebtEstimate(BigDecimal cashOut, BigDecimal capital, BigDecimal interest) {}
}
