package com.easyfinance.financialflows.application.usecase;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.EventAgg;
import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.EventRow;
import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.PrincipalBalances;
import com.easyfinance.financialflows.application.response.FlowViews.BySnapshots;
import com.easyfinance.financialflows.application.response.FlowViews.Coverage;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialEventView;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialEventsPage;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialFlowsView;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialNetWorthChange;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialPositionView;
import com.easyfinance.financialflows.application.response.FlowViews.PeriodFlows;
import com.easyfinance.financialflows.application.response.FlowViews.PeriodInfo;
import com.easyfinance.financialflows.application.response.FlowViews.PositionComponents;
import com.easyfinance.financialflows.application.response.FlowViews.PositionCoverage;
import com.easyfinance.financialflows.application.service.FlowsMath;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService.Snapshot;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** EF-09 read use cases. Pure reads (readOnly transaction = one consistent snapshot); any active member may read. */
@Service
public class FinancialFlowsUseCase {

    public static final String SCOPE = "FINANCIAL";
    static final String NON_FINANCIAL_ASSETS = "NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12";
    static final String CONSUMPTION_ASSETS = "CONSUMPTION_MAY_INCLUDE_ASSET_ACQUISITIONS_EF12";
    private static final Set<String> CLASSES = Set.of("CONSUMPTION", "FINANCIAL_COST", "PRINCIPAL_REPAYMENT", "NON_CASH_PRINCIPAL", "LOAN_PROCEEDS", "LENDING", "LENDING_RECOVERY",
            "OPERATING_INCOME", "FINANCIAL_INCOME", "TRANSFER", "NON_CASH_OR_UNDATED", "ASSET_ACQUISITION", "ASSET_IMPROVEMENT", "ASSET_DISPOSAL_PROCEEDS");

    private final LiquidityContext ctx;
    private final FinancialFlowsRepositoryPort repository;
    private final LiquidityRepositoryPort liquidity;
    private final LiquiditySnapshotService snapshots;
    private final CompletenessService completeness;
    private final PeriodResolutionService periods;
    private final com.easyfinance.assets.application.service.AssetValuationReader assets;

    public FinancialFlowsUseCase(LiquidityContext ctx, FinancialFlowsRepositoryPort repository, LiquidityRepositoryPort liquidity, LiquiditySnapshotService snapshots,
                                 CompletenessService completeness, PeriodResolutionService periods,
                                 com.easyfinance.assets.application.service.AssetValuationReader assets) {
        this.assets = assets;
        this.ctx = ctx;
        this.repository = repository;
        this.liquidity = liquidity;
        this.snapshots = snapshots;
        this.completeness = completeness;
        this.periods = periods;
    }

    private static List<Warning> structural(boolean consumption, boolean assetsRecognized) {
        List<Warning> out = new ArrayList<>();
        if (!assetsRecognized) {
            out.add(new Warning(NON_FINANCIAL_ASSETS, "The scope is the FINANCIAL net worth: non-financial assets and liabilities (property, vehicles, others) are not included (EF-12).", Map.of("scope", SCOPE)));
        }
        if (consumption) {
            out.add(new Warning(CONSUMPTION_ASSETS, "Economic consumption may include asset acquisitions (a car, an appliance) until non-financial assets exist (EF-12).", Map.of()));
        }
        return out;
    }

    private void range(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new BusinessRuleViolationException("FLOWS_RANGE_INVALID", "from and to are required and from cannot be after to.");
        }
        if (to.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("TO_IN_FUTURE", "to cannot be after today (" + ctx.today() + ").");
        }
        if (from.plusYears(10).isBefore(to)) {
            throw new BusinessRuleViolationException("FLOWS_RANGE_TOO_LARGE", "The range cannot exceed 10 years.");
        }
    }

    private BigDecimal netPosition(Snapshot s, PrincipalBalances p) {
        return s.liquidity().add(p.receivables()).subtract(p.debts()).subtract(s.cardLiabilities());
    }

    @Transactional(readOnly = true)
    public FinancialFlowsView flows(Long accountId, LocalDate from, LocalDate to, String groupBy, PeriodType periodType, Integer cycleStartDay, Long participantId) {
        ctx.reader(accountId);
        range(from, to);
        String group = groupBy == null ? "TOTAL" : groupBy.toUpperCase();
        if (!group.equals("TOTAL") && !group.equals("PERIOD")) {
            throw new BusinessRuleViolationException("FLOWS_GROUP_BY_INVALID", "groupBy must be TOTAL or PERIOD.");
        }
        if (participantId != null && !liquidity.isActiveMember(accountId, participantId)) {
            throw new BusinessRuleViolationException("FLOWS_PARTICIPANT_INVALID", "participantId must be an active participant of the account.");
        }
        PeriodType effectiveType = periodType == null ? PeriodType.CALENDAR_MONTH : periodType;
        // The period parameters are validated with EVERY groupBy (D6): RETROSPECTIVE_CYCLE without cycleStartDay is 422 also with TOTAL.
        var periodResolver = periods.resolver(accountId, periodType, cycleStartDay);
        List<ResolvedPeriod> resolved = group.equals("PERIOD") ? periodResolver.covering(from, to) : List.of();
        if (!group.equals("PERIOD") && cycleStartDay != null) {
            throw new BusinessRuleViolationException("PERIOD_CYCLE_START_DAY_NOT_ALLOWED", "cycleStartDay only applies with groupBy=PERIOD.");
        }
        LocalDate cutoff = snapshots.cutoff(accountId).orElse(null);
        List<EventAgg> rows = repository.eventAggregates(accountId, from, to, cutoff, participantId);

        List<PeriodFlows> items = new ArrayList<>();
        for (ResolvedPeriod p : resolved) {
            LocalDate start = p.start().isBefore(from) ? from : p.start();
            LocalDate end = p.end().isAfter(to) ? to : p.end();
            items.add(period(accountId, p.label().toString(), start, end, rows, cutoff, participantId));
        }
        PeriodFlows total = period(accountId, "TOTAL", from, to, rows, cutoff, participantId);
        var done = completeness.forAccount(accountId, to, from);
        var gaps = repository.movementsWithoutCash(accountId);
        List<Warning> data = new ArrayList<>();
        if (gaps.debtMovements() > 0) {
            data.add(new Warning("HISTORICAL_MOVEMENTS_WITHOUT_CASH_EFFECT", "Loan capital movements registered without cash effect exist; they do not enter the cash flows and do not degrade completeness by themselves.",
                    Map.of("debtMovements", gaps.debtMovements(), "debtAmount", gaps.debtAmount(), "undated", gaps.debtMovementsUndated(), "receivableMovements", gaps.receivableMovements())));
        }
        addReferenceWarnings(accountId, data);
        if (total.financialNetWorthChange().bySnapshots() != null) {
            addOriginWarnings(accountId, data);
        }
        Coverage coverage = new Coverage("FULL_RANGE", cutoff == null ? "NONE" : "FROM_CUTOFF", cutoff, total.financialNetWorthChange().bySnapshots() == null ? "UNAVAILABLE" : "AVAILABLE", "EXACT_DATED_CHANGES_ONLY");
        return new FinancialFlowsView(accountId, from, to, group, effectiveType.name(), SCOPE, null, items, total, coverage, FlowsMath.bridge(rows), done.status(), done.limitations(),
                structural(total.consumption().total().signum() != 0, assets.anyAsset(accountId) && com.easyfinance.assets.application.service.AssetValuationReader.anyRecognized(assets.at(accountId, to))), data);
    }

    /**
     * Informative findings about cash references that ALREADY exist (they cannot be created any more: CASH_REFERENCE_EXCEEDS_RECORD). Nothing is rewritten and the
     * classification keeps capping them (LEAST), so no figure changes; they never degrade completeness (decision: they are data findings, not missing balances).
     */
    private void addReferenceWarnings(long accountId, List<Warning> data) {
        var exceeding = repository.exceedingReferences(accountId);
        if (exceeding.count() > 0) {
            data.add(new Warning("REFERENCE_AMOUNT_EXCEEDS_RECORD", "Movements registered as ALREADY_RECORDED_ELSEWHERE reference expenses / incomes for more than their amount; the excess is not reclassified "
                    + "(the classification is capped at the amount of the record). Review or cancel the movements.",
                    Map.of("count", exceeding.count(), "excessAmount", exceeding.amount(), "expenseIds", exceeding.expenseIds(), "incomeIds", exceeding.incomeIds())));
        }
        var unavailable = repository.unavailableReferences(accountId);
        if (unavailable.count() > 0) {
            data.add(new Warning("REFERENCE_RECORD_UNAVAILABLE", "Movements registered as ALREADY_RECORDED_ELSEWHERE reference an expense / income that is cancelled, deleted or cannot be reclassified; "
                    + "those references have no effect on the classification.",
                    Map.of("count", unavailable.count(), "referencedAmount", unavailable.amount(), "expenseIds", unavailable.expenseIds(), "incomeIds", unavailable.incomeIds())));
        }
    }

    /** Debts / receivables whose origin has no EXACT date are never dated: they are counted in full at every past date (informative, completeness is not degraded). */
    private void addOriginWarnings(long accountId, List<Warning> data) {
        var u = repository.uncertainOrigins(accountId);
        if (u.debts() > 0) {
            data.add(new Warning("DEBT_ORIGIN_DATE_UNCERTAIN", "Some loans have an initial principal without an exact date, so they are counted in full at every past date.",
                    Map.of("count", u.debts(), "currentPrincipal", u.debtsPrincipal())));
        }
        if (u.receivables() > 0) {
            data.add(new Warning("RECEIVABLE_ORIGIN_DATE_UNCERTAIN", "Some receivables have an opening balance without an exact date, so they are counted in full at every past date.",
                    Map.of("count", u.receivables(), "currentPrincipal", u.receivablesPrincipal())));
        }
    }

    private PeriodFlows period(long accountId, String label, LocalDate start, LocalDate end, List<EventAgg> all, LocalDate cutoff, Long participantId) {
        List<EventAgg> rows = all.stream().filter(r -> !r.date().isBefore(start) && !r.date().isAfter(end)).toList();
        var t = FlowsMath.totals(rows, cutoff != null);
        BySnapshots snap = null;
        BigDecimal difference = null;
        List<com.easyfinance.financialflows.application.response.FlowViews.Explanation> explanations = List.of();
        BigDecimal unexplained = null;
        if (participantId == null && cutoff != null && !start.minusDays(1).isBefore(cutoff)) {
            Snapshot a = snapshots.at(accountId, start.minusDays(1));
            Snapshot b = snapshots.at(accountId, end);
            if (a.liquidityAvailable() && b.liquidityAvailable() && a.notYetOpenAccountIds().isEmpty()) {
                BigDecimal s0 = netPosition(a, repository.principalAt(accountId, start.minusDays(1)));
                BigDecimal s1 = netPosition(b, repository.principalAt(accountId, end));
                snap = new BySnapshots(s0, s1, s1.subtract(s0));
                difference = snap.delta().subtract(t.byFlows().total());
                explanations = FlowsMath.explain(difference, t);
                unexplained = FlowsMath.unexplained(difference, explanations);
            }
        }
        return new PeriodFlows(new PeriodInfo(label, start, end), t.consumption(), t.income(), t.economicResult(), t.cash(), t.nonMonetary(),
                new FinancialNetWorthChange(t.byFlows(), snap, difference, explanations, unexplained));
    }

    @Transactional(readOnly = true)
    public FinancialPositionView position(Long accountId, LocalDate asOfParam) {
        ctx.reader(accountId);
        LocalDate asOf = asOfParam == null ? ctx.today() : asOfParam;
        if (asOf.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("ASOF_IN_FUTURE", "asOf cannot be after today (" + ctx.today() + ").");
        }
        Snapshot s = snapshots.at(accountId, asOf);
        PrincipalBalances p = repository.principalAt(accountId, asOf);
        var done = completeness.forAccount(accountId, asOf, null);
        BigDecimal net = s.liquidityAvailable() ? netPosition(s, p) : null;
        // EF-12: with registered assets the position also reports the non-financial component (recognized assets only; null otherwise, as before)
        var assetPoints = assets.anyAsset(accountId) ? assets.at(accountId, asOf) : List.<com.easyfinance.assets.application.service.AssetValuationReader.Point>of();
        boolean recognized = com.easyfinance.assets.application.service.AssetValuationReader.anyRecognized(assetPoints);
        BigDecimal otherAssets = !recognized ? null : com.easyfinance.assets.application.service.AssetValuationReader.total(assetPoints);
        PositionComponents components = new PositionComponents(s.liquidityAvailable() ? s.liquidity() : null, p.receivables(), p.debts(), s.cardAvailable() ? s.cardLiabilities() : BigDecimal.ZERO, otherAssets, null);
        LocalDate cutoff = snapshots.cutoff(accountId).orElse(null);
        BigDecimal card = s.cardAvailable() ? s.cardLiabilities() : BigDecimal.ZERO;
        var reconciliation = new com.easyfinance.financialflows.application.response.FlowViews.ReconciliationToLiquidity(
                s.liquidityAvailable() ? s.liquidity() : null, card, s.liquidityAvailable() ? s.liquidity().subtract(card) : null, p.receivables(), p.debts(), net,
                "liquidNetPosition (liquidity - cardLiabilities) + receivablesPrincipal - debtsPrincipal = financialNetPosition");
        List<Warning> data = new ArrayList<>();
        if (asOf.isBefore(ctx.today())) {
            addOriginWarnings(accountId, data);
        }
        if (!s.inactiveCardIds().isEmpty()) {
            data.add(new Warning("INACTIVE_CARD_WITH_BALANCE", s.inactiveCardIds().size() + " inactive card(s) keep a residual liability that still counts in the card liabilities.",
                    Map.of("financialAccountIds", s.inactiveCardIds(), "inactive", true)));
        }
        BigDecimal totalNetWorth = net == null || otherAssets == null ? null : net.add(otherAssets);
        return new FinancialPositionView(accountId, asOf, SCOPE, components, net, totalNetWorth, new PositionCoverage(s.liquidityAvailable() ? "AVAILABLE" : "UNAVAILABLE", cutoff, "EXACT_DATED_CHANGES_ONLY", "EXACT_DATED_CHANGES_ONLY"),
                done.status(), done.limitations(), structural(false, recognized), data, reconciliation, com.easyfinance.liquidity.domain.BalanceMath.CARD_LIABILITY_BASIS);
    }

    @Transactional(readOnly = true)
    public FinancialEventsPage events(Long accountId, LocalDate from, LocalDate to, String economicClass, int page, int size) {
        ctx.reader(accountId);
        range(from, to);
        if (page < 0 || size < 1 || size > 200) {
            throw new BusinessRuleViolationException("PAGINATION_INVALID", "page must be >= 0 and size between 1 and 200.");
        }
        String cls = economicClass == null ? null : economicClass.toUpperCase();
        if (cls != null && !CLASSES.contains(cls)) {
            throw new BusinessRuleViolationException("ECONOMIC_CLASS_INVALID", "economicClass must be one of " + new java.util.TreeSet<>(CLASSES) + ".");
        }
        List<EventRow> rows = repository.events(accountId, from, to, cls, page, size);
        long total = repository.countEvents(accountId, from, to, cls);
        List<FinancialEventView> content = rows.stream().map(r -> new FinancialEventView(r.eventId(), r.date(), r.sourceType(), r.sourceId(), r.component(), r.economicClass(), r.cashSection(),
                r.monetary(), r.amount(), r.consumption(), r.financingCost(), r.liquidity(), r.card(), r.debt(), r.receivable(), r.netWorth(), r.financialAccountId(), r.paymentMethodId(),
                r.participantId(), r.domain(), r.flags())).toList();
        return new FinancialEventsPage(content, page, size, total, (int) Math.ceil(total / (double) size), repository.countsByClass(accountId, from, to));
    }
}
