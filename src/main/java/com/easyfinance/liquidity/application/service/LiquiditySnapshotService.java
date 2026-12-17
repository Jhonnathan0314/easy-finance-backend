package com.easyfinance.liquidity.application.service;

import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.domain.BalanceMath;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Liquid total and card liability of the whole account at a date, computed with EXACTLY the same views and {@link BalanceMath} as the balances (so the financial
 * position and the financial flows cannot disagree with them). Only ACTIVE financial accounts whose opening balance is on or before the date are usable; the others
 * are reported, never imputed. Pure reads.
 */
@Service
public class LiquiditySnapshotService {

    /** liquidityAvailable: at least one liquid account is usable; cardAvailable likewise for cards. */
    public record Snapshot(LocalDate asOf, BigDecimal liquidity, BigDecimal cardLiabilities, boolean liquidityAvailable, boolean cardAvailable, int activeAccounts, int usableAccounts,
                           List<Long> notYetOpenAccountIds, List<Long> uninitializedAccountIds, List<Long> inactiveCardIds) {
    }

    private final LiquidityRepositoryPort repository;
    private final CardLiabilityReader cards;

    public LiquiditySnapshotService(LiquidityRepositoryPort repository, CardLiabilityReader cards) {
        this.repository = repository;
        this.cards = cards;
    }

    /** Earliest ACTIVE opening balance date of the account (the "cutoff"), if any account is initialized. */
    public Optional<LocalDate> cutoff(long accountId) {
        return repository.activeOpenings(accountId).values().stream().map(OpeningRow::balanceDate).min(LocalDate::compareTo);
    }

    public Snapshot at(long accountId, LocalDate asOf) {
        List<FaRow> accounts = repository.listFinancialAccounts(accountId, "ACTIVE", null);
        Map<Long, OpeningRow> openings = repository.activeOpenings(accountId);
        Map<Long, Map<String, BigDecimal>> liquid = repository.totalsPerAccount(accountId, "LIQUIDITY", asOf);
        BigDecimal liquidity = BigDecimal.ZERO;
        BigDecimal liabilities = BigDecimal.ZERO;
        boolean liquidityAvailable = false;
        boolean cardAvailable = false;
        int usable = 0;
        List<Long> notYet = new ArrayList<>();
        List<Long> uninitialized = new ArrayList<>();
        for (FaRow fa : accounts) {
            OpeningRow opening = openings.get(fa.id());
            if (opening == null) {
                uninitialized.add(fa.id());
                continue;
            }
            if (asOf.isBefore(opening.balanceDate())) {
                notYet.add(fa.id());
                continue;
            }
            usable++;
            if (fa.kind().isLiquid()) {
                liquidityAvailable = true;
                liquidity = liquidity.add(BalanceMath.liquid(opening.amount(), liquid.getOrDefault(fa.id(), Map.of())).computed());
            }
        }
        // cards: ONE reader (EF-11). ACTIVE cards plus INACTIVE ones that keep a residual liability, which never disappears from the liability / position.
        List<Long> inactiveCards = new ArrayList<>();
        for (CardLiabilityReader.CardBalance c : cards.usableCards(accountId, asOf)) {
            cardAvailable = true;
            liabilities = liabilities.add(cards.financialLiability(c.operationalCard()));
            if (c.inactive()) {
                usable++;
                inactiveCards.add(c.account().id());
            }
        }
        // Operational cards without a financial-account link still contribute to the liability
        // snapshot; they have no bank balance and therefore must not be imputed to an account.
        for (var c : cards.operationalCards(accountId, asOf)) {
            if (c.financialAccountId() == null && c.debtTotal().signum() > 0) {
                cardAvailable = true;
                liabilities = liabilities.add(cards.financialLiability(c));
            }
        }
        return new Snapshot(asOf, liquidity, liabilities, liquidityAvailable, cardAvailable, accounts.size(), usable, notYet, uninitialized, inactiveCards);
    }
}
