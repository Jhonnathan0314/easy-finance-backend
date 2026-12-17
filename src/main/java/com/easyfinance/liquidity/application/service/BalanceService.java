package com.easyfinance.liquidity.application.service;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.UnassignedAgg;
import com.easyfinance.liquidity.application.response.LiquidityViews.BalanceView;
import com.easyfinance.liquidity.application.response.LiquidityViews.UnassignedView;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.domain.BalanceMath;
import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Balance computation shared by the queries and the reconciliation (R1, R6, R7). Pure reads. */
@Service
public class BalanceService {

    public static final String UNASSIGNED_CODE = "UNASSIGNED_MOVEMENTS";

    private final LiquidityRepositoryPort repository;
    private final CompletenessService completeness;
    private final CardLiabilityReader cards;

    public BalanceService(LiquidityRepositoryPort repository, CompletenessService completeness, CardLiabilityReader cards) {
        this.repository = repository;
        this.completeness = completeness;
        this.cards = cards;
    }

    public static String domain(FinancialAccountKind kind) {
        return kind.isLiquid() ? "LIQUIDITY" : "CARD";
    }

    /** Data: movements no financial account owns. Visible, excluded from every balance, never imputed. */
    public List<Warning> dataWarnings(UnassignedView unassigned) {
        if (unassigned.count() == 0) {
            return List.of();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("count", unassigned.count());
        details.put("amount", unassigned.amount());
        details.put("inflows", unassigned.inflows());
        details.put("outflows", unassigned.outflows());
        return List.of(new Warning(UNASSIGNED_CODE, unassigned.count() + " movement(s) without a financial account are excluded from the balances.", details));
    }

    public UnassignedView unassigned(long accountId, String domain, LocalDate afterExclusive, LocalDate asOf) {
        if (afterExclusive == null) {
            return new UnassignedView(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }
        UnassignedAgg agg = repository.unassigned(accountId, domain, afterExclusive, asOf);
        return new UnassignedView(agg.count(), agg.net(), agg.inflows(), agg.outflows());
    }

    public record Computation(FaRow fa, OpeningRow opening, BigDecimal computed, BalanceMath.Breakdown liquid, BalanceMath.CardBreakdown card, UnassignedView unassigned) {
    }

    /** Computation of a financial account at {@code asOf}; the account must have an opening balance and asOf must not precede it. */
    public Computation compute(long accountId, FaRow fa, OpeningRow opening, LocalDate asOf) {
        if (asOf.isBefore(opening.balanceDate())) {
            throw new BusinessRuleViolationException("ASOF_BEFORE_OPENING", "asOf (" + asOf + ") precedes the opening balance date (" + opening.balanceDate() + ").");
        }
        String domain = domain(fa.kind());
        UnassignedView unassigned = unassigned(accountId, domain, opening.balanceDate(), asOf);
        if (fa.kind().isLiquid()) {
            Map<String, BigDecimal> totals = repository.totals(accountId, fa.id(), domain, opening.balanceDate(), asOf);
            BalanceMath.Breakdown b = BalanceMath.liquid(opening.amount(), totals);
            return new Computation(fa, opening, b.computed(), b, null, unassigned);
        }
        BalanceMath.CardBreakdown c = cards.breakdown(accountId, fa.id(), opening, asOf);
        return new Computation(fa, opening, c.computed(), null, c, unassigned);
    }

    /** Additive field: how the liability of a card is interpreted (null for liquid accounts). */
    static String basis(FaRow fa) {
        return fa.kind().isLiquid() ? null : BalanceMath.CARD_LIABILITY_BASIS;
    }

    public BalanceView view(long accountId, FaRow fa, LocalDate asOf) {
        OpeningRow opening = repository.activeOpening(accountId, fa.id()).orElse(null);
        if (!fa.kind().isLiquid()) {
            var card = cards.operationalCards(accountId, asOf).stream().filter(c -> java.util.Objects.equals(c.financialAccountId(), fa.id())).findFirst();
            if (card.isPresent()) {
                var c = card.get();
                return new BalanceView(fa.id(), fa.name(), fa.kind().name(), fa.kind().accountClass(), asOf, null, null,
                        null, null, null, null, null, null, c.debtTotal(), "OK", "COMPLETE", List.of(), List.of(),
                        new UnassignedView(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), List.of(), null, null, null, BalanceMath.CARD_LIABILITY_BASIS);
            }
        }
        if (opening == null) {
            var c = completeness.forFinancialAccount(accountId, fa, null, asOf);
            return new BalanceView(fa.id(), fa.name(), fa.kind().name(), fa.kind().accountClass(), asOf, null, null, null, null, null, null, null, null, null, "NOT_INITIALIZED", c.status(),
                    List.of(), List.of(), new UnassignedView(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), c.limitations(), null, null, null, basis(fa));
        }
        Computation c = compute(accountId, fa, opening, asOf);
        var done = completeness.forFinancialAccount(accountId, fa, opening, asOf);
        List<Warning> data = new ArrayList<>(dataWarnings(c.unassigned()));
        BalanceMath.Breakdown l = c.liquid();
        BalanceMath.CardBreakdown card = c.card();
        return new BalanceView(fa.id(), fa.name(), fa.kind().name(), fa.kind().accountClass(), asOf, opening.balanceDate(), opening.amount(),
                l == null ? null : l.inflows(), l == null ? null : l.outflows(), l == null ? null : l.transfersIn(), l == null ? null : l.transfersOut(),
                card == null ? null : card.charges(), card == null ? null : card.payments(), c.computed(), "OK", done.status(), List.of(), data, c.unassigned(), done.limitations(),
                l == null ? null : l.loanProceeds(), l == null ? null : l.moneyLent(), l == null ? null : l.collections(), basis(fa));
    }
}
