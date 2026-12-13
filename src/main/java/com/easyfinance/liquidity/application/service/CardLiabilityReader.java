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

/**
 * THE single reader of the card liability (EF-11, rule A). Liquidity balances / ledger / reconciliations, the financial position, the fund obligations and the card billing module all obtain
 * the liability of a card through this class (view {@link BalanceMath#CARD_LIABILITY_VIEW} + {@link BalanceMath#card}); nobody re-interprets the card movements. Pure reads.
 */
@Service
public class CardLiabilityReader {

    /** A card the liability counts for: ACTIVE cards always; INACTIVE cards only while they keep a residual liability (> 0), flagged {@code inactive}. */
    public record CardBalance(FaRow account, OpeningRow opening, BalanceMath.CardBreakdown breakdown, boolean inactive) {
        public BigDecimal balance() {
            return breakdown.computed();
        }
    }

    private final LiquidityRepositoryPort repository;

    public CardLiabilityReader(LiquidityRepositoryPort repository) {
        this.repository = repository;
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
        Map<Long, OpeningRow> openings = repository.activeOpenings(accountId);
        Map<Long, Map<String, BigDecimal>> totals = repository.totalsPerAccount(accountId, "CARD", asOf);
        return repository.listFinancialAccounts(accountId, null, com.easyfinance.liquidity.domain.FinancialAccountKind.CREDIT_CARD).stream().map(fa -> {
            OpeningRow opening = openings.get(fa.id());
            if (opening == null || asOf.isBefore(opening.balanceDate())) {
                return null;
            }
            var breakdown = BalanceMath.card(opening.amount(), totals.getOrDefault(fa.id(), Map.of()));
            boolean inactive = !"ACTIVE".equals(fa.status());
            if (inactive && breakdown.computed().signum() <= 0) {
                return null;
            }
            return new CardBalance(fa, opening, breakdown, inactive);
        }).filter(java.util.Objects::nonNull).collect(Collectors.toList());
    }
}
