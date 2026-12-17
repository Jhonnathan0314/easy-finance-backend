package com.easyfinance.liquidity.application.service;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.domain.BalanceMath;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.easyfinance.cards.application.response.SimpleCardViews;

/**
 * THE single reader of the card liability (EF-11, rule A). Liquidity balances / ledger / reconciliations, the financial position, the fund obligations and the card billing module all obtain
 * the liability of a card through this class (view {@link BalanceMath#CARD_LIABILITY_VIEW} + {@link BalanceMath#card}); nobody re-interprets the card movements. Pure reads.
 */
@Service
public class CardLiabilityReader {

    /** A card the liability counts for: ACTIVE cards always; INACTIVE cards only while they keep a residual liability (> 0), flagged {@code inactive}. */
    public record CardBalance(FaRow account, OpeningRow opening, BalanceMath.CardBreakdown breakdown, boolean inactive, SimpleCardViews.CardView operationalCard) {
        public BigDecimal balance() {
            return breakdown.computed();
        }
    }

    private final LiquidityRepositoryPort repository;
    private final OperationalCardDebtReader operational;

    public CardLiabilityReader(LiquidityRepositoryPort repository, OperationalCardDebtReader operational) {
        this.repository = repository;
        this.operational = operational;
    }

    /** Breakdown of one card at {@code asOf} (must not precede the opening). */
    public BalanceMath.CardBreakdown breakdown(long accountId, long financialAccountId, OpeningRow opening, LocalDate asOf) {
        return BalanceMath.card(opening.amount(), repository.totals(accountId, financialAccountId, "CARD", opening.balanceDate(), asOf));
    }

    /** Signed totals by source type of one card in (afterExclusive, toInclusive]. */
    public Map<String, BigDecimal> totals(long accountId, long financialAccountId, LocalDate afterExclusive, LocalDate toInclusive) {
        return repository.totals(accountId, financialAccountId, "CARD", afterExclusive, toInclusive);
    }

    /**
     * Every usable card of the account at {@code asOf} (opening on or before the date): ACTIVE ones, plus INACTIVE ones whose residual liability is greater than zero (they never disappear
     * from the liability, the position or the cupo just because they are inactive).
     */
    public List<CardBalance> usableCards(long accountId, LocalDate asOf) {
        Map<Long, FaRow> accounts = repository.listFinancialAccounts(accountId, null, com.easyfinance.liquidity.domain.FinancialAccountKind.CREDIT_CARD).stream().collect(Collectors.toMap(FaRow::id, a -> a));
        return operational.activeCards(accountId, asOf).stream().filter(c -> c.financialAccountId() != null && accounts.containsKey(c.financialAccountId())).map(c -> {
            FaRow fa = accounts.get(c.financialAccountId());
            OpeningRow opening = repository.activeOpenings(accountId).get(fa.id());
            var breakdown = new BalanceMath.CardBreakdown(BigDecimal.ZERO, c.debtTotal(), BigDecimal.ZERO, c.debtTotal());
            boolean inactive = !"ACTIVE".equals(fa.status());
            if (inactive && breakdown.computed().signum() <= 0) {
                return null;
            }
            return new CardBalance(fa, opening, breakdown, inactive, c);
        }).filter(java.util.Objects::nonNull).collect(Collectors.toList());
    }

    public List<SimpleCardViews.CardView> operationalCards(long accountId, LocalDate asOf) {
        return operational.activeCards(accountId, asOf);
    }

    /**
     * Installment capital is already represented by debtsPrincipal.  It remains part of
     * the card module's debtTotal, but must not be added a second time to the financial
     * position's card-liability component.
     */
    public BigDecimal financialLiability(SimpleCardViews.CardView card) {
        BigDecimal installmentCapital = card.consumptions().stream()
                .filter(SimpleCardViews.ConsumptionView::installment)
                .map(SimpleCardViews.ConsumptionView::capitalPending)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return card.debtTotal().subtract(installmentCapital).max(BigDecimal.ZERO);
    }
}
