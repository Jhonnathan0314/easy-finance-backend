package com.easyfinance.networth.application.usecase;

import com.easyfinance.assets.application.service.AssetAccess;
import com.easyfinance.assets.application.service.AssetValuationReader;
import com.easyfinance.assets.application.service.AssetValuationReader.Changes;
import com.easyfinance.assets.application.service.AssetValuationReader.Point;
import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort;
import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.PrincipalBalances;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialFlowsView;
import com.easyfinance.financialflows.application.response.FlowViews.PeriodFlows;
import com.easyfinance.financialflows.application.usecase.FinancialFlowsUseCase;
import com.easyfinance.funds.application.usecase.FundQueryUseCase;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService;
import com.easyfinance.liquidity.application.service.LiquiditySnapshotService.Snapshot;
import com.easyfinance.networth.application.response.NetWorthViews.AssetLine;
import com.easyfinance.networth.application.response.NetWorthViews.AssetsByValuation;
import com.easyfinance.networth.application.response.NetWorthViews.BySnapshots;
import com.easyfinance.networth.application.response.NetWorthViews.Components;
import com.easyfinance.networth.application.response.NetWorthViews.DebtsPrincipal;
import com.easyfinance.networth.application.response.NetWorthViews.FinancialByFlows;
import com.easyfinance.networth.application.response.NetWorthViews.NetWorthChangesView;
import com.easyfinance.networth.application.response.NetWorthViews.NetWorthView;
import com.easyfinance.networth.application.response.NetWorthViews.OwnerValue;
import com.easyfinance.networth.application.response.NetWorthViews.Reconciliation;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Total net worth (EF-12), read-only. It composes ONLY existing readers: the liquidity snapshot (liquidity and card liabilities), the debts / receivables principal readers of EF-09, the EF-10 reserved
 * funds (informative, already inside the liquidity) and the asset valuation reader. No store, no adjusting line: the decomposition of a change is the financial one (EF-09, v3) plus the valuation
 * changes of the assets, and the difference between snapshots and flows is the financial one (the asset part telescopes exactly).
 */
@Service
public class NetWorthUseCase {

    static final String FORMULA = "totalNetWorth = financialNetPosition (liquidity + receivablesPrincipal - debtsPrincipal - cardLiabilities) + nonFinancialAssets";

    private final LiquidityContext ctx;
    private final AssetAccess access;
    private final AssetValuationReader assets;
    private final FinancialFlowsRepositoryPort flowsRepository;
    private final FinancialFlowsUseCase flows;
    private final LiquiditySnapshotService snapshots;
    private final CompletenessService completeness;
    private final FundQueryUseCase funds;

    public NetWorthUseCase(LiquidityContext ctx, AssetAccess access, AssetValuationReader assets, FinancialFlowsRepositoryPort flowsRepository, FinancialFlowsUseCase flows,
                           LiquiditySnapshotService snapshots, CompletenessService completeness, FundQueryUseCase funds) {
        this.ctx = ctx;
        this.access = access;
        this.assets = assets;
        this.flowsRepository = flowsRepository;
        this.flows = flows;
        this.snapshots = snapshots;
        this.completeness = completeness;
        this.funds = funds;
    }

    @Transactional(readOnly = true)
    public NetWorthView netWorth(Long accountId, LocalDate asOfParam) {
        access.reader(accountId);
        LocalDate asOf = asOfParam == null ? ctx.today() : asOfParam;
        if (asOf.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("ASOF_IN_FUTURE", "asOf cannot be after today (" + ctx.today() + ").");
        }
        Snapshot s = snapshots.at(accountId, asOf);
        PrincipalBalances p = flowsRepository.principalAt(accountId, asOf);
        var done = completeness.forAccount(accountId, asOf, null);
        List<Point> points = assets.at(accountId, asOf);
        BigDecimal nonFinancial = AssetValuationReader.total(points);
        BigDecimal card = s.cardAvailable() ? s.cardLiabilities() : BigDecimal.ZERO;
        BigDecimal liquidity = s.liquidityAvailable() ? s.liquidity() : null;
        BigDecimal financialNet = liquidity == null ? null : liquidity.add(p.receivables()).subtract(p.debts()).subtract(card);
        BigDecimal total = financialNet == null ? null : financialNet.add(nonFinancial);
        BigDecimal excludingLiquidity = nonFinancial.add(p.receivables()).subtract(p.debts()).subtract(card);

        // the debts linked to an asset are informative: they are ALREADY inside debtsPrincipal (counted once)
        BigDecimal linked = BigDecimal.ZERO;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Point pt : points) {
            if (pt.linkedDebtId() != null && pt.linkedDebtRemaining() != null && seen.add(pt.linkedDebtId())) {
                linked = linked.add(pt.linkedDebtRemaining());
            }
        }
        DebtsPrincipal debts = new DebtsPrincipal(linked, p.debts().subtract(linked), p.debts());
        Components components = new Components(liquidity, p.receivables(), nonFinancial, debts, card, BigDecimal.ZERO, "NOT_MODELED_BY_DESIGN");

        BigDecimal reserved = null;
        if (liquidity != null) {
            var availability = funds.availability(accountId, asOf, null);
            reserved = availability.reserved();
        }

        List<AssetLine> lines = new ArrayList<>();
        Map<Long, BigDecimal> byOwner = new LinkedHashMap<>();
        for (Point pt : points) {
            var a = pt.asset();
            var c = pt.computed();
            BigDecimal attributable = pt.attributable();
            if (attributable != null) {
                byOwner.merge(a.scope().name().equals("INDIVIDUAL") ? a.ownerParticipantId() : null, attributable, BigDecimal::add);
            }
            var valuation = c.value().valuation();
            BigDecimal equity = attributable != null && pt.linkedDebtRemaining() != null ? attributable.subtract(pt.linkedDebtRemaining()) : null;
            lines.add(new AssetLine(a.id(), a.name(), a.kind().name(), c.recognition(), c.value().commercial(), attributable, c.percent(), c.improvementsSinceValuation(), c.investmentNotYetValued(),
                    c.costBasis(), pt.linkedDebtRemaining(), equity, valuation == null ? null : valuation.date(), valuation != null && com.easyfinance.assets.domain.AssetValueMath.stale(valuation.date(), asOf)));
        }
        List<OwnerValue> owners = byOwner.entrySet().stream().map(e -> new OwnerValue(e.getKey(), e.getValue())).toList();

        List<Warning> structural = new ArrayList<>();
        structural.add(new Warning("OTHER_LIABILITIES_NOT_MODELED", "Liabilities other than debts and card liabilities are not modeled by design; otherLiabilities is 0.", Map.of()));
        List<Warning> data = new ArrayList<>();
        long unrecognized = points.stream().filter(pt -> "NOT_RECOGNIZED".equals(pt.computed().recognition())).count();
        if (unrecognized > 0) {
            data.add(new Warning("ASSETS_NOT_RECOGNIZED", unrecognized + " asset(s) without a declared valuation on or before the date are excluded from the net worth (never valued at zero).", Map.of("count", unrecognized)));
        }
        long stale = points.stream().filter(pt -> pt.computed().value().valuation() != null && !"DISPOSED".equals(pt.computed().recognition())
                && com.easyfinance.assets.domain.AssetValueMath.stale(pt.computed().value().valuation().date(), asOf)).count();
        if (stale > 0) {
            data.add(new Warning("STALE_VALUATIONS", stale + " asset valuation(s) are more than 12 months old.", Map.of("count", stale)));
        }
        if (liquidity == null) {
            data.add(new Warning("TOTAL_NET_WORTH_UNAVAILABLE", "The liquidity cannot be computed (no opening balances): totalNetWorth is null; use netWorthExcludingLiquidity.", Map.of()));
        }
        return new NetWorthView(accountId, asOf, "TOTAL", components, financialNet, total, excludingLiquidity, reserved, lines, owners,
                new Reconciliation(financialNet, nonFinancial, total, FORMULA), done.status(), done.limitations(), structural, data);
    }

    @Transactional(readOnly = true)
    public NetWorthChangesView changes(Long accountId, LocalDate from, LocalDate to) {
        access.reader(accountId);
        FinancialFlowsView view = flows.flows(accountId, from, to, "TOTAL", null, null, null);
        PeriodFlows t = view.total();
        var byFlows = t.financialNetWorthChange().byFlows();
        FinancialByFlows financial = new FinancialByFlows(t.income().operating(), t.income().financial(), t.consumption().total(), byFlows.capitalizedInvestment(), t.nonMonetary().withheldPrincipal(),
                byFlows.assetDisposalProceeds(), byFlows.total());
        LocalDate before = from.minusDays(1);
        Changes changes = assets.changes(accountId, before, to);
        var d = changes.total();
        AssetsByValuation byValuation = new AssetsByValuation(d.recognition(), d.revaluation(), d.ownershipAdjustment(), d.disposal(), d.total());
        BigDecimal totalByFlows = financial.total().add(byValuation.total());
        var fin = t.financialNetWorthChange();
        BySnapshots snap = null;
        BigDecimal difference = null;
        BigDecimal unexplained = null;
        if (fin.bySnapshots() != null) {
            BigDecimal start = fin.bySnapshots().start().add(AssetValuationReader.total(assets.at(accountId, before)));
            BigDecimal end = fin.bySnapshots().end().add(AssetValuationReader.total(assets.at(accountId, to)));
            snap = new BySnapshots(start, end, end.subtract(start));
            difference = snap.delta().subtract(totalByFlows);
            unexplained = fin.unexplained();
        }
        return new NetWorthChangesView(accountId, from, to, financial, byValuation, totalByFlows, snap, difference, snap == null ? List.of() : fin.explanations(), unexplained, view.completeness(), view.limitations());
    }
}
