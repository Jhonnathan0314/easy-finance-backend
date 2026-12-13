package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.ReconciliationRow;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.StatementRow;
import com.easyfinance.cards.application.response.CardViews.CauseView;
import com.easyfinance.cards.application.response.CardViews.ComponentComparison;
import com.easyfinance.cards.application.response.CardViews.ReconciliationView;
import com.easyfinance.cards.application.response.CardViews.StatementComparisonView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.cards.application.service.CardBillingService;
import com.easyfinance.cards.application.service.CardBillingService.Comparison;
import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Reconciliation of a declared statement against the calculated figures. It NEVER writes anything but the reconciliation itself (no expense, no payment, no adjustment). It becomes STALE when a
 * relevant movement changes (movements_hash): checked when listed and when registering another one. Unexplained differences stay open and are never absorbed.
 */
@Service
public class CardReconciliationUseCase {

    public record Cause(String component, String causeCode, BigDecimal explainedAmount, String note) {
    }

    public record Register(Long statementId, List<Cause> causes, String note, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardRepositoryPort repository;
    private final LiquidityRepositoryPort liquidity;
    private final CardBillingService billing;
    private final ObjectMapper json;

    public CardReconciliationUseCase(LiquidityContext ctx, CardAccess access, CardRepositoryPort repository, LiquidityRepositoryPort liquidity, CardBillingService billing, ObjectMapper json) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.liquidity = liquidity;
        this.billing = billing;
        this.json = json.copy().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T read(String s, TypeReference<T> t) {
        try {
            return json.readValue(s, t);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private ReconciliationView view(ReconciliationRow r, boolean stale, boolean replayed) {
        List<ComponentComparison> components = read(r.comparisonJson(), new TypeReference<>() {
        });
        List<CauseView> causes = read(r.causesJson(), new TypeReference<>() {
        });
        List<Warning> limitations = read(r.limitationsJson(), new TypeReference<>() {
        });
        return new ReconciliationView(r.id(), r.financialAccountId(), r.statementId(), components, causes, r.totalDifference(), r.explainedAmount(), r.unexplained(), r.status(), r.completeness(), limitations,
                r.note(), stale, r.movementsHash(), r.createdAt(), replayed);
    }

    private boolean stale(long accountId, FaRow card, ReconciliationRow r) {
        StatementRow s = repository.findStatement(accountId, card.id(), r.statementId()).orElse(null);
        OpeningRow opening = liquidity.activeOpening(accountId, card.id()).orElse(null);
        if (s == null || opening == null || !"ACTIVE".equals(s.status())) {
            return true;
        }
        return !billing.hash(accountId, card, s, opening).equals(r.movementsHash());
    }

    @Transactional(readOnly = true)
    public StatementComparisonView comparison(Long accountId, Long financialAccountId, Long statementId) {
        access.reader(accountId);
        FaRow card = access.card(accountId, financialAccountId);
        StatementRow s = repository.findStatement(accountId, financialAccountId, statementId).orElseThrow(CardStatementUseCase::notFound);
        return billing.comparison(accountId, card, s).view();
    }

    @Transactional(readOnly = true)
    public List<ReconciliationView> list(Long accountId, Long financialAccountId, Long statementId) {
        access.reader(accountId);
        FaRow card = access.card(accountId, financialAccountId);
        repository.findStatement(accountId, financialAccountId, statementId).orElseThrow(CardStatementUseCase::notFound);
        return repository.listReconciliations(accountId, financialAccountId, statementId).stream().map(r -> view(r, stale(accountId, card, r), false)).toList();
    }

    @Transactional
    public ReconciliationView register(Long accountId, Long financialAccountId, Register c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        if (c.statementId() == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_INVALID", "statementId is required.");
        }
        List<CauseView> causes = new ArrayList<>();
        BigDecimal explained = BigDecimal.ZERO;
        for (Cause cause : c.causes() == null ? List.<Cause>of() : c.causes()) {
            String component = cause.component() == null ? null : cause.component().toUpperCase();
            String code = cause.causeCode() == null ? null : cause.causeCode().toUpperCase();
            if (component == null || !CardRules.COMPONENTS.contains(component) || code == null || !CardRules.RECONCILIATION_CAUSES.contains(code)) {
                throw new BusinessRuleViolationException("RECONCILIATION_CAUSE_INVALID", "Each cause needs a valid component " + new java.util.TreeSet<>(CardRules.COMPONENTS) + " and causeCode "
                        + new java.util.TreeSet<>(CardRules.RECONCILIATION_CAUSES) + ".");
            }
            BigDecimal amount = cause.explainedAmount() == null ? null : CardSupport.amount(cause.explainedAmount().abs(), "RECONCILIATION_CAUSE_INVALID", "explainedAmount", false)
                    .multiply(BigDecimal.valueOf(cause.explainedAmount().signum()));
            if (amount == null) {
                throw new BusinessRuleViolationException("RECONCILIATION_CAUSE_INVALID", "explainedAmount is required.");
            }
            causes.add(new CauseView(component, code, amount, CardSupport.text(cause.note(), 300, "RECONCILIATION_CAUSE_INVALID", "note")));
            explained = explained.add(amount);
        }
        String note = CardSupport.text(c.note(), 500, "RECONCILIATION_INVALID", "note");
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "RECONCILIATION", key);
        repository.lockCard(accountId, financialAccountId);
        String hash = CardSupport.hash("reconciliation", financialAccountId, c.statementId(), write(causes), note);
        ReconciliationRow existing = repository.reconciliationByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existing, stale(accountId, card, existing), true);
        }
        StatementRow s = repository.findStatement(accountId, financialAccountId, c.statementId()).orElseThrow(CardStatementUseCase::notFound);
        if (!"ACTIVE".equals(s.status())) {
            throw new ConflictException("STATEMENT_NOT_ACTIVE", "Only an ACTIVE statement can be reconciled.");
        }
        Comparison cmp = billing.comparison(accountId, card, s);
        if (!cmp.reconcilable()) {
            throw new BusinessRuleViolationException("STATEMENT_NOT_RECONCILABLE", "The statement cannot be reconciled (the card has no opening, or the statement starts on or before it).");
        }
        StatementComparisonView view = cmp.view();
        BigDecimal total = view.totalDifference() == null ? BigDecimal.ZERO : view.totalDifference();
        BigDecimal unexplained = total.subtract(explained);
        String status = total.signum() == 0 ? "MATCHED" : unexplained.signum() == 0 ? "DIFFERENCE_EXPLAINED" : "DIFFERENCE_OPEN";
        ReconciliationRow created = repository.insertReconciliation(accountId, financialAccountId, s.id(), write(view.components()), write(causes), total, explained, unexplained, view.movementsHash(),
                view.completeness(), write(view.limitations()), status, note, key, hash, actor.userId());
        ctx.audit("CARD_RECONCILIATION_REGISTERED", "CARD_RECONCILIATION", created.id(), accountId, map("financialAccountId", financialAccountId, "statementId", s.id()), null,
                map("status", status, "totalDifference", total, "explained", explained, "unexplained", unexplained));
        return view(created, false, false);
    }
}
