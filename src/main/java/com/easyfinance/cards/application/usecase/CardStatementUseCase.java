package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.application.port.out.CardRepositoryPort;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.NewStatement;
import com.easyfinance.cards.application.port.out.CardRepositoryPort.StatementRow;
import com.easyfinance.cards.application.response.CardViews;
import com.easyfinance.cards.application.response.CardViews.StatementView;
import com.easyfinance.cards.application.service.CardAccess;
import com.easyfinance.cards.application.service.CardAccess.Actor;
import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Statements DECLARED by the bank: immutable (the bank commands). Only cancel (with reason) or replace (cancel + new one that points to it). Coherence of the components is validated and WARNED
 * (STATEMENT_COMPONENTS_INCONSISTENT), never rejected. The ACTIVE statements of a card never overlap. A statement that starts on or before the opening of the card is accepted as a read-only declared
 * statement (it cannot be reconciled). Lock order: account FOR SHARE -> idempotency key -> financial account of the card FOR UPDATE -> statement.
 */
@Service
public class CardStatementUseCase {

    public record DeclareStatement(LocalDate periodStart, LocalDate cutDate, LocalDate dueDate, BigDecimal previousBalance, BigDecimal purchases, BigDecimal installments, BigDecimal interest, BigDecimal fees,
                                   BigDecimal otherCharges, BigDecimal credits, BigDecimal payments, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment, BigDecimal declaredCreditLimit,
                                   BigDecimal declaredUsed, BigDecimal declaredAvailable, String sourceRef, String reason, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final CardAccess access;
    private final CardRepositoryPort repository;
    private final LiquidityRepositoryPort liquidity;

    public CardStatementUseCase(LiquidityContext ctx, CardAccess access, CardRepositoryPort repository, LiquidityRepositoryPort liquidity) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.liquidity = liquidity;
    }

    public static NotFoundException notFound() {
        return new NotFoundException("STATEMENT_NOT_FOUND", "Statement was not found.");
    }

    StatementView view(StatementRow r, boolean replayed, OpeningRow opening) {
        List<Warning> warnings = new ArrayList<>();
        BigDecimal diff = CardRules.componentsDifference(r.previousBalance(), r.purchases(), r.installments(), r.interest(), r.fees(), r.otherCharges(), r.credits(), r.payments(), r.statementTotal());
        if (diff != null && diff.signum() != 0) {
            warnings.add(new Warning("STATEMENT_COMPONENTS_INCONSISTENT", "The declared components do not add up to the declared total (previous + purchases + installments + interest + fees + other - credits - payments); "
                    + "the bank commands, nothing is rejected.", Map.of("difference", diff)));
        }
        if (opening != null && !r.periodStart().isAfter(opening.balanceDate())) {
            warnings.add(new Warning("STATEMENT_BEFORE_OPENING", "The statement starts on or before the opening of the card: it is stored as a read-only declared statement and cannot be reconciled.",
                    Map.of("openingDate", opening.balanceDate().toString())));
        }
        return new StatementView(r.id(), r.financialAccountId(), r.periodStart(), r.cutDate(), r.dueDate(), r.previousBalance(), r.purchases(), r.installments(), r.interest(), r.fees(), r.otherCharges(),
                r.credits(), r.payments(), r.statementTotal(), r.paymentTotal(), r.minimumPayment(), r.minimumPayment() != null, r.declaredCreditLimit(), r.declaredUsed(), r.declaredAvailable(), r.sourceRef(),
                r.status(), r.replacesStatementId(), r.cancelReason(), CardViews.BASIS_DECLARED, r.createdAt(), replayed, warnings);
    }

    private NewStatement validate(DeclareStatement c) {
        if (c.periodStart() == null || c.cutDate() == null || c.statementTotal() == null) {
            throw new BusinessRuleViolationException("STATEMENT_DATE_INVALID", "periodStart, cutDate and statementTotal are required.");
        }
        if (c.periodStart().isAfter(c.cutDate())) {
            throw new BusinessRuleViolationException("STATEMENT_DATE_INVALID", "periodStart cannot be after cutDate.");
        }
        if (c.cutDate().isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("STATEMENT_DATE_INVALID", "cutDate cannot be after today (" + ctx.today() + "): a statement is declared once the bank issued it.");
        }
        if (c.dueDate() != null && c.dueDate().isBefore(c.cutDate())) {
            throw new BusinessRuleViolationException("STATEMENT_DATE_INVALID", "dueDate cannot be before cutDate.");
        }
        String code = "STATEMENT_AMOUNT_INVALID";
        BigDecimal total = c.statementTotal();
        if (total.stripTrailingZeros().scale() > 2 || total.abs().compareTo(CardSupport.MAX) > 0) {
            throw new BusinessRuleViolationException(code, "statementTotal must have at most 2 decimals.");
        }
        BigDecimal limit = c.declaredCreditLimit() == null ? null : CardSupport.amount(c.declaredCreditLimit(), code, "declaredCreditLimit", true);
        return new NewStatement(c.periodStart(), c.cutDate(), c.dueDate(), CardSupport.optionalAmount(c.previousBalance(), code, "previousBalance"), CardSupport.optionalAmount(c.purchases(), code, "purchases"),
                CardSupport.optionalAmount(c.installments(), code, "installments"), CardSupport.optionalAmount(c.interest(), code, "interest"), CardSupport.optionalAmount(c.fees(), code, "fees"),
                CardSupport.optionalAmount(c.otherCharges(), code, "otherCharges"), CardSupport.optionalAmount(c.credits(), code, "credits"), CardSupport.optionalAmount(c.payments(), code, "payments"),
                total.setScale(2), CardSupport.optionalAmount(c.paymentTotal(), code, "paymentTotal"), CardSupport.optionalAmount(c.minimumPayment(), code, "minimumPayment"), limit,
                CardSupport.optionalAmount(c.declaredUsed(), code, "declaredUsed"), c.declaredAvailable() == null ? null : c.declaredAvailable().setScale(2, java.math.RoundingMode.UNNECESSARY),
                CardSupport.text(c.sourceRef(), 300, code, "sourceRef"));
    }

    private static String hash(long fa, Long replaced, NewStatement s) {
        return CardSupport.hash("statement", fa, replaced, s.periodStart(), s.cutDate(), s.dueDate(), s.previousBalance(), s.purchases(), s.installments(), s.interest(), s.fees(), s.otherCharges(), s.credits(),
                s.payments(), s.statementTotal(), s.paymentTotal(), s.minimumPayment(), s.declaredCreditLimit(), s.declaredUsed(), s.declaredAvailable(), s.sourceRef());
    }

    @Transactional
    public StatementView declare(Long accountId, Long financialAccountId, DeclareStatement c) {
        return write(accountId, financialAccountId, null, c);
    }

    @Transactional
    public StatementView replace(Long accountId, Long financialAccountId, Long statementId, DeclareStatement c) {
        return write(accountId, financialAccountId, statementId, c);
    }

    private StatementView write(Long accountId, Long financialAccountId, Long replacedId, DeclareStatement c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        NewStatement s = validate(c);
        String reason = replacedId == null ? null : CardSupport.text(c.reason(), 500, "STATEMENT_REASON_REQUIRED", "reason");
        if (replacedId != null && reason == null) {
            throw new BusinessRuleViolationException("STATEMENT_REASON_REQUIRED", "reason is required to replace a statement (max 500 characters).");
        }
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "STATEMENT", key);
        repository.lockCard(accountId, financialAccountId);
        String hash = hash(financialAccountId, replacedId, s);
        OpeningRow opening = liquidity.activeOpening(accountId, financialAccountId).orElse(null);
        StatementRow existing = repository.statementByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(existing, true, opening);
        }
        StatementRow replaced = null;
        if (replacedId != null) {
            replaced = repository.findStatement(accountId, financialAccountId, replacedId).orElseThrow(CardStatementUseCase::notFound);
            if (!"ACTIVE".equals(replaced.status())) {
                throw new ConflictException("STATEMENT_NOT_ACTIVE", "Only an ACTIVE statement can be replaced.");
            }
        }
        if (repository.statementOverlaps(accountId, financialAccountId, s.periodStart(), s.cutDate(), replacedId)) {
            throw new BusinessRuleViolationException("STATEMENT_PERIOD_OVERLAP", "The period " + s.periodStart() + ".." + s.cutDate() + " overlaps another active statement of the card.");
        }
        if (replaced != null) {
            repository.cancelStatement(accountId, replaced.id(), "Replaced: " + reason, actor.userId());
        }
        StatementRow created = repository.insertStatement(accountId, financialAccountId, s, replacedId, key, hash, actor.userId());
        Map<String, Object> state = map("periodStart", s.periodStart(), "cutDate", s.cutDate(), "dueDate", s.dueDate(), "statementTotal", s.statementTotal(), "paymentTotal", s.paymentTotal(),
                "minimumPayment", s.minimumPayment());
        if (replaced != null) {
            ctx.audit("CARD_STATEMENT_REPLACED", "CARD_STATEMENT", created.id(), accountId, map("financialAccountId", financialAccountId, "replacedStatementId", replaced.id(), "reason", reason),
                    map("periodStart", replaced.periodStart(), "cutDate", replaced.cutDate(), "statementTotal", replaced.statementTotal()), state);
        } else {
            ctx.audit("CARD_STATEMENT_DECLARED", "CARD_STATEMENT", created.id(), accountId, map("financialAccountId", financialAccountId), null, state);
        }
        return view(created, false, opening);
    }

    @Transactional
    public StatementView cancel(Long accountId, Long financialAccountId, Long statementId, String reason) {
        Actor actor = access.writer(accountId);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessRuleViolationException("STATEMENT_REASON_REQUIRED", "reason is required (max 500 characters).");
        }
        FaRow card = access.card(accountId, financialAccountId);
        access.requireMayWrite(actor, card);
        ctx.lockAccountShared(accountId);
        repository.lockCard(accountId, financialAccountId);
        StatementRow s = repository.findStatement(accountId, financialAccountId, statementId).orElseThrow(CardStatementUseCase::notFound);
        OpeningRow opening = liquidity.activeOpening(accountId, financialAccountId).orElse(null);
        if ("CANCELLED".equals(s.status())) {
            return view(s, true, opening);
        }
        repository.cancelStatement(accountId, statementId, reason.trim(), actor.userId());
        StatementRow cancelled = repository.findStatement(accountId, financialAccountId, statementId).orElseThrow();
        ctx.audit("CARD_STATEMENT_CANCELLED", "CARD_STATEMENT", statementId, accountId, map("financialAccountId", financialAccountId, "reason", reason.trim()),
                map("periodStart", s.periodStart(), "cutDate", s.cutDate(), "statementTotal", s.statementTotal(), "status", s.status()), map("status", cancelled.status()));
        return view(cancelled, false, opening);
    }

    @Transactional(readOnly = true)
    public PageView<StatementView> list(Long accountId, Long financialAccountId, String status) {
        access.reader(accountId);
        access.card(accountId, financialAccountId);
        if (status != null && !status.equals("ACTIVE") && !status.equals("CANCELLED")) {
            throw new BusinessRuleViolationException("STATEMENT_STATUS_INVALID", "status must be ACTIVE or CANCELLED.");
        }
        OpeningRow opening = liquidity.activeOpening(accountId, financialAccountId).orElse(null);
        List<StatementView> content = repository.listStatements(accountId, financialAccountId, status).stream().map(r -> view(r, false, opening)).toList();
        return new PageView<>(content, 0, Math.max(content.size(), 1), content.size(), 1);
    }

    @Transactional(readOnly = true)
    public StatementView get(Long accountId, Long financialAccountId, Long statementId) {
        access.reader(accountId);
        access.card(accountId, financialAccountId);
        return view(repository.findStatement(accountId, financialAccountId, statementId).orElseThrow(CardStatementUseCase::notFound), false, liquidity.activeOpening(accountId, financialAccountId).orElse(null));
    }
}
