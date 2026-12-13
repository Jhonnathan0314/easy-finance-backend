package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.StatementRow;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.TermsRow;
import com.easyfinance.cards.application.response.CardViews;
import com.easyfinance.cards.application.response.CardViews.TermsListView;
import com.easyfinance.cards.application.response.CardViews.TermsView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * DECLARED billing terms of a card, versioned: a POST never edits the previous version, it closes it the day before the new one starts. No interest is ever calculated from the rates.
 * Lock order: account FOR SHARE -> idempotency key -> financial account of the card FOR UPDATE.
 */
@Service
public class CardTermsUseCase {

    public record CreateTerms(LocalDate effectiveFrom, BigDecimal creditLimit, String cutRule, Integer cutDay, String dueRule, Integer dueDays, Integer dueDay, BigDecimal eaRate, BigDecimal monthlyRate,
                              BigDecimal defaultRate, String note, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardRepositoryPort repository;

    public CardTermsUseCase(LiquidityContext ctx, CardAccess access, CardRepositoryPort repository) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
    }

    static TermsView view(TermsRow r, boolean replayed) {
        return new TermsView(r.id(), r.financialAccountId(), r.effectiveFrom(), r.effectiveTo(), r.creditLimit(), r.cutRule(), r.cutDay(), r.dueRule(), r.dueDays(), r.dueDay(), r.eaRate(), r.monthlyRate(),
                r.defaultRate(), "DECLARED", r.note(), r.status(), CardViews.BASIS_DECLARED, r.createdAt(), replayed, List.of());
    }

    private static BigDecimal rate(BigDecimal v, String field) {
        if (v == null) {
            return null;
        }
        if (v.signum() < 0 || v.compareTo(new BigDecimal("1000")) > 0 || v.stripTrailingZeros().scale() > 4) {
            throw new BusinessRuleViolationException("CARD_TERMS_INVALID", field + " must be between 0 and 1000 with at most 4 decimals (informative only, never used to compute interest).");
        }
        return v;
    }

    @Transactional
    public TermsView create(Long accountId, Long financialAccountId, CreateTerms c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        LocalDate from = c.effectiveFrom() == null ? ctx.today() : c.effectiveFrom();
        if (from.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "effectiveFrom cannot be after today (" + ctx.today() + ").");
        }
        String cutRule = c.cutRule() == null ? null : c.cutRule().toUpperCase();
        String dueRule = c.dueRule() == null ? null : c.dueRule().toUpperCase();
        if ("FIXED_DAY".equals(cutRule)) {
            if (c.cutDay() == null || c.cutDay() < 1 || c.cutDay() > 31) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "cutDay must be between 1 and 31 with cutRule FIXED_DAY (the last day of the month is used when the day does not exist).");
            }
        } else if ("PER_STATEMENT".equals(cutRule)) {
            if (c.cutDay() != null) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "cutDay must be empty with cutRule PER_STATEMENT.");
            }
        } else {
            throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "cutRule must be FIXED_DAY or PER_STATEMENT.");
        }
        if ("DAYS_AFTER_CUT".equals(dueRule)) {
            if (c.dueDays() == null || c.dueDays() < 0 || c.dueDays() > 90 || c.dueDay() != null) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "dueDays must be between 0 and 90 (and dueDay empty) with dueRule DAYS_AFTER_CUT.");
            }
        } else if ("FIXED_DAY".equals(dueRule)) {
            if (c.dueDay() == null || c.dueDay() < 1 || c.dueDay() > 31 || c.dueDays() != null) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "dueDay must be between 1 and 31 (and dueDays empty) with dueRule FIXED_DAY.");
            }
        } else if ("PER_STATEMENT".equals(dueRule)) {
            if (c.dueDays() != null || c.dueDay() != null) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "dueDays / dueDay must be empty with dueRule PER_STATEMENT.");
            }
        } else {
            throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "dueRule must be DAYS_AFTER_CUT, FIXED_DAY or PER_STATEMENT.");
        }
        BigDecimal limit = null;
        if (c.creditLimit() != null) {
            limit = CardSupport.amount(c.creditLimit(), "CARD_TERMS_INVALID", "creditLimit", true);
        }
        BigDecimal ea = rate(c.eaRate(), "eaRate");
        BigDecimal monthly = rate(c.monthlyRate(), "monthlyRate");
        BigDecimal def = rate(c.defaultRate(), "defaultRate");
        String note = CardSupport.text(c.note(), 500, "CARD_TERMS_INVALID", "note");
        String hash = CardSupport.hash("terms", financialAccountId, from, limit, cutRule, c.cutDay(), dueRule, c.dueDays(), c.dueDay(), ea, monthly, def, note);

        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "TERMS", key);
        repository.lockCard(accountId, financialAccountId);
        TermsRow existing = repository.termsByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existing, true);
        }
        List<TermsRow> versions = repository.listTerms(accountId, financialAccountId, false);
        for (TermsRow v : versions) {
            if (!v.effectiveFrom().isBefore(from)) {
                throw new BusinessRuleViolationException("CARD_TERMS_OVERLAP", "A version of the terms already starts on or after " + from + " (" + v.effectiveFrom()
                        + "): the history is never rewritten, declare the new version from a later date.");
            }
        }
        for (StatementRow s : repository.listStatements(accountId, financialAccountId, "ACTIVE")) {
            if (!from.isBefore(s.periodStart()) && !from.isAfter(s.cutDate())) {
                throw new BusinessRuleViolationException("CARD_TERMS_INVALID", "effectiveFrom (" + from + ") falls inside the declared statement period " + s.periodStart() + ".." + s.cutDate()
                        + ": a period with a declared statement is never rewritten.");
            }
        }
        TermsRow open = versions.stream().filter(v -> v.effectiveTo() == null).findFirst().orElse(null);
        if (open != null) {
            repository.closeTerms(accountId, open.id(), from.minusDays(1), actor.userId());
        }
        TermsRow created = repository.insertTerms(accountId, financialAccountId, from, limit, cutRule, c.cutDay(), dueRule, c.dueDays(), c.dueDay(), ea, monthly, def, note, key, hash, actor.userId());
        ctx.audit("CARD_TERMS_CREATED", "CARD_TERMS", created.id(), accountId, map("financialAccountId", financialAccountId, "effectiveFrom", from, "closedPreviousId", open == null ? null : open.id()), null,
                map("creditLimit", limit, "cutRule", cutRule, "cutDay", c.cutDay(), "dueRule", dueRule, "dueDays", c.dueDays(), "dueDay", c.dueDay()));
        return view(created, false);
    }

    @Transactional(readOnly = true)
    public TermsListView list(Long accountId, Long financialAccountId, boolean history, LocalDate asOfParam) {
        access.reader(accountId);
        access.card(accountId, financialAccountId);
        LocalDate asOf = asOfParam == null ? ctx.today() : asOfParam;
        List<TermsRow> rows = repository.listTerms(accountId, financialAccountId, history);
        TermsRow current = rows.stream().filter(r -> "ACTIVE".equals(r.status()) && !r.effectiveFrom().isAfter(asOf) && (r.effectiveTo() == null || !r.effectiveTo().isBefore(asOf))).findFirst().orElse(null);
        return new TermsListView(financialAccountId, asOf, current == null ? null : view(current, false), rows.stream().map(r -> view(r, false)).toList(), CardViews.BASIS_DECLARED);
    }
}
