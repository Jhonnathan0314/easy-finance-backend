package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.CompositionRow;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.InstallmentDebt;
import com.easyfinance.cards.application.response.CardViews.OpeningCompositionView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Composition of the opening balance of a card (rule B): declared_total (what the bank shows) = installment_capital (CALCULATED from the linked installment debts at the opening date, ids and hash
 * frozen) + revolving_balance (calculated, not editable). The EF-08 opening of the card must be the revolving balance; nothing is blocked or adjusted when it is not: the card is PARTIAL with
 * CARD_OPENING_COMPOSITION_MISSING / CARD_OPENING_MISMATCH. The capital of installment purchases is ALREADY the debt, so it is never a card liability.
 */
@Service
public class CardOpeningCompositionUseCase {

    public record SetComposition(BigDecimal declaredTotal, String note, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardRepositoryPort repository;
    private final LiquidityRepositoryPort liquidity;

    public CardOpeningCompositionUseCase(LiquidityContext ctx, CardAccess access, CardRepositoryPort repository, LiquidityRepositoryPort liquidity) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.liquidity = liquidity;
    }

    private OpeningCompositionView view(long accountId, FaRow card, CompositionRow r, OpeningRow opening, boolean replayed) {
        List<Warning> warnings = new ArrayList<>();
        if (opening == null) {
            warnings.add(new Warning("ACCOUNT_NOT_INITIALIZED", "The card has no EF-08 opening balance yet.", Map.of()));
        }
        if (r == null) {
            if (opening != null) {
                warnings.add(new Warning("CARD_OPENING_COMPOSITION_MISSING", "The opening composition is not registered, so the capital of installment purchases may be counted twice.", Map.of("openingAmount", opening.amount())));
            }
            return new OpeningCompositionView(null, card.id(), opening == null ? null : opening.balanceDate(), null, null, List.of(), null, null, opening == null ? null : opening.amount(),
                    opening == null ? "NOT_INITIALIZED" : "CARD_OPENING_COMPOSITION_MISSING", null, null, "DECLARED", "CALCULATED", null, null, replayed, warnings);
        }
        BigDecimal difference = opening == null ? null : opening.amount().subtract(r.revolvingBalance());
        String status = opening == null ? "NOT_INITIALIZED" : difference.signum() == 0 ? "OK" : "CARD_OPENING_MISMATCH";
        if ("CARD_OPENING_MISMATCH".equals(status)) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("openingAmount", opening.amount());
            d.put("revolvingBalance", r.revolvingBalance());
            d.put("difference", difference);
            warnings.add(new Warning("CARD_OPENING_MISMATCH", "The EF-08 opening of the card must be the revolving balance of the composition; it differs (nothing is adjusted automatically).", d));
        }
        if (r.revolvingBalance().signum() < 0) {
            warnings.add(new Warning("INSTALLMENT_CAPITAL_EXCEEDS_DECLARED_TOTAL", "The installment capital exceeds the declared total: review the debts linked to the card / their payment method.",
                    Map.of("declaredTotal", r.declaredTotal(), "installmentCapital", r.installmentCapital())));
        }
        BigDecimal current = opening == null ? null : repository.installmentDebtsAt(accountId, card.id(), opening.balanceDate()).stream().map(InstallmentDebt::principal).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new OpeningCompositionView(r.id(), card.id(), r.asOfDate(), r.declaredTotal(), r.installmentCapital(), r.installmentDebtIds(), r.installmentHash(), r.revolvingBalance(),
                opening == null ? null : opening.amount(), status, difference, r.note(), "DECLARED", "CALCULATED", current, r.createdAt(), replayed, warnings);
    }

    @Transactional
    public OpeningCompositionView set(Long accountId, Long financialAccountId, SetComposition c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        BigDecimal declared = CardSupport.amount(c.declaredTotal(), "CARD_OPENING_COMPOSITION_INVALID", "declaredTotal", false);
        String note = CardSupport.text(c.note(), 500, "CARD_OPENING_COMPOSITION_INVALID", "note");
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "COMPOSITION", key);
        repository.lockCard(accountId, financialAccountId);
        String hash = CardSupport.hash("composition", financialAccountId, declared, note);
        CompositionRow existing = repository.compositionByKey(accountId, key).orElse(null);
        OpeningRow opening = liquidity.activeOpening(accountId, financialAccountId).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(accountId, card, existing, opening, true);
        }
        if (opening == null) {
            throw new BusinessRuleViolationException("CARD_OPENING_COMPOSITION_INVALID", "The card has no EF-08 opening balance: register it first (the composition is attached to its date).");
        }
        List<InstallmentDebt> debts = repository.installmentDebtsAt(accountId, financialAccountId, opening.balanceDate());
        BigDecimal capital = debts.stream().map(InstallmentDebt::principal).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<Long, BigDecimal> byDebt = new LinkedHashMap<>();
        debts.forEach(d -> byDebt.put(d.debtId(), d.principal()));
        CompositionRow previous = repository.activeComposition(accountId, financialAccountId).orElse(null);
        if (previous != null) {
            repository.cancelComposition(accountId, previous.id(), actor.userId());
        }
        CompositionRow created = repository.insertComposition(accountId, financialAccountId, opening.balanceDate(), declared, capital, new ArrayList<>(byDebt.keySet()), CardRules.installmentHash(byDebt), note, key, hash,
                actor.userId());
        ctx.audit("CARD_OPENING_COMPOSITION_SET", "CARD_OPENING_COMPOSITION", created.id(), accountId, map("financialAccountId", financialAccountId, "replacedId", previous == null ? null : previous.id()),
                previous == null ? null : map("declaredTotal", previous.declaredTotal(), "installmentCapital", previous.installmentCapital(), "revolvingBalance", previous.revolvingBalance()),
                map("declaredTotal", declared, "installmentCapital", capital, "revolvingBalance", created.revolvingBalance(), "debtIds", created.installmentDebtIds()));
        return view(accountId, card, created, opening, false);
    }

    @Transactional(readOnly = true)
    public OpeningCompositionView get(Long accountId, Long financialAccountId) {
        access.reader(accountId);
        FaRow card = access.card(accountId, financialAccountId);
        return view(accountId, card, repository.activeComposition(accountId, financialAccountId).orElse(null), liquidity.activeOpening(accountId, financialAccountId).orElse(null), false);
    }
}
