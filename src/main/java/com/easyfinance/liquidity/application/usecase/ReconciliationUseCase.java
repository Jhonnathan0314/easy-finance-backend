package com.easyfinance.liquidity.application.usecase;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.CreateReconciliation;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.ReconciliationInput;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Reconciliations;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.FaRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.OpeningRow;
import com.easyfinance.liquidity.application.port.out.LiquidityRepositoryPort.ReconRow;
import com.easyfinance.liquidity.application.response.LiquidityViews.ReconciliationPreviewView;
import com.easyfinance.liquidity.application.response.LiquidityViews.ReconciliationView;
import com.easyfinance.liquidity.application.response.LiquidityViews.UnassignedView;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.easyfinance.liquidity.application.service.BalanceService;
import com.easyfinance.liquidity.application.service.CompletenessService;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.liquidity.domain.ReconciliationRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Balance reconciliation (R8): declared vs computed, ADMIN only, NO automatic adjustments. Structural (EF-09 pending) and data (unassigned) warnings are persisted apart; the
 * difference is also shown decomposed (differenceAfterUnassigned). preview -> create is protected by planHash; create is idempotent by idempotencyKey.
 */
@Service
public class ReconciliationUseCase implements Reconciliations {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final LiquidityContext ctx;
    private final LiquidityRepositoryPort repository;
    private final BalanceService balances;
    private final CompletenessService completeness;

    public ReconciliationUseCase(LiquidityContext ctx, LiquidityRepositoryPort repository, BalanceService balances, CompletenessService completeness) {
        this.ctx = ctx;
        this.repository = repository;
        this.balances = balances;
        this.completeness = completeness;
    }

    private record Computed(FaRow fa, OpeningRow opening, LocalDate asOf, BigDecimal declared, BigDecimal computed, UnassignedView unassigned, List<Warning> data,
                            CompletenessService.Completeness completeness, String movementsHash, String planHash) {
        BigDecimal difference() {
            return ReconciliationRules.difference(declared, computed);
        }
    }

    private Computed compute(Long accountId, Long financialAccountId, LocalDate asOfDate, BigDecimal declaredBalance) {
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        if (asOfDate == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_DATE_REQUIRED", "asOfDate is required.");
        }
        BigDecimal declared = LiquidityContext.scale2(declaredBalance, "RECONCILIATION_AMOUNT_INVALID", "declaredBalance is required with at most 2 decimals.");
        if (asOfDate.isAfter(ctx.today())) {
            throw new BusinessRuleViolationException("RECONCILIATION_DATE_IN_FUTURE", "asOfDate cannot be after today (" + ctx.today() + ").");
        }
        OpeningRow opening = repository.activeOpening(accountId, financialAccountId)
                .orElseThrow(() -> new BusinessRuleViolationException("FINANCIAL_ACCOUNT_NOT_INITIALIZED", "The financial account has no opening balance."));
        if (asOfDate.isBefore(opening.balanceDate())) {
            throw new BusinessRuleViolationException("RECONCILIATION_DATE_BEFORE_OPENING", "asOfDate precedes the opening balance date (" + opening.balanceDate() + ").");
        }
        var c = balances.compute(accountId, fa, opening, asOfDate);
        var keys = repository.movementKeys(accountId, financialAccountId, BalanceService.domain(fa.kind()), opening.balanceDate(), asOfDate);
        String movementsHash = ReconciliationRules.movementsHash(opening.id(), opening.balanceDate(), opening.amount(), asOfDate, keys, c.unassigned().count(), c.unassigned().amount());
        // the completeness is part of the plan: if a limitation appears or disappears between the preview and the creation, the preview is stale
        var done = completeness.forFinancialAccount(accountId, fa, opening, asOfDate);
        String fingerprint = done.status() + done.limitations().stream().map(w -> w.code() + "=" + w.details()).toList();
        String planHash = ReconciliationRules.planHash(accountId, financialAccountId, asOfDate, declared, c.computed(), movementsHash + "|" + ReconciliationRules.sha256(fingerprint));
        return new Computed(fa, opening, asOfDate, declared, c.computed(), c.unassigned(), balances.dataWarnings(c.unassigned()), done, movementsHash, planHash);
    }

    @Override
    @Transactional(readOnly = true)
    public ReconciliationPreviewView preview(Long accountId, Long financialAccountId, ReconciliationInput input) {
        ctx.admin(accountId);
        Computed c = compute(accountId, financialAccountId, input.asOfDate(), input.declaredBalance());
        BigDecimal diff = c.difference();
        return new ReconciliationPreviewView(financialAccountId, c.asOf(), c.declared(), c.computed(), diff, c.unassigned().count(), c.unassigned().amount(),
                ReconciliationRules.differenceAfterUnassigned(diff, c.unassigned().amount()), ReconciliationRules.statusFor(diff), c.completeness().status(), List.of(), c.data(),
                c.movementsHash(), c.planHash(), c.completeness().limitations());
    }

    @Override
    @Transactional
    public ReconciliationView create(Long accountId, Long financialAccountId, CreateReconciliation command) {
        var user = ctx.user();
        ctx.admin(accountId);
        String key = LiquidityContext.requireKey(command.idempotencyKey());
        if (command.planHash() == null || command.planHash().isBlank()) {
            throw new BusinessRuleViolationException("RECONCILIATION_PLAN_HASH_REQUIRED", "planHash is required.");
        }
        BigDecimal declared = LiquidityContext.scale2(command.declaredBalance(), "RECONCILIATION_AMOUNT_INVALID", "declaredBalance is required with at most 2 decimals.");
        String requestHash = ReconciliationRules.sha256("recon|" + financialAccountId + '|' + command.asOfDate() + '|' + declared.toPlainString() + '|' + command.planHash());
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "RECON", key);
        repository.lockFinancialAccounts(accountId, List.of(financialAccountId));
        ReconRow existing = repository.reconciliationByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(requestHash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return view(accountId, existing, true);
        }
        Computed c = compute(accountId, financialAccountId, command.asOfDate(), declared);
        if (!c.planHash().equals(command.planHash())) {
            throw new ConflictException("RECONCILIATION_PREVIEW_STALE", "The movements or balances changed since the preview; request a new preview.");
        }
        ReconRow created = repository.insertReconciliation(accountId, financialAccountId, c.asOf(), c.declared(), c.computed(), c.unassigned().count(), c.unassigned().amount(), c.movementsHash(),
                c.planHash(), c.completeness().status(), "[]", json(c.data()), json(c.completeness().limitations()), ReconciliationRules.statusFor(c.difference()), key, requestHash, user.userId());
        ctx.audit("BALANCE_RECONCILIATION_CREATED", "BALANCE_RECONCILIATION", created.id(), accountId,
                map("financialAccountId", financialAccountId, "asOfDate", c.asOf(), "completeness", c.completeness().status(), "limitations", c.completeness().limitations().stream().map(Warning::code).toList(), "unassignedCount", c.unassigned().count()),
                null, map("declaredBalance", c.declared(), "computedBalance", c.computed(), "difference", c.difference(), "status", created.status()));
        return view(accountId, created, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReconciliationView> list(Long accountId, Long financialAccountId) {
        ctx.reader(accountId);
        repository.findFinancialAccount(accountId, financialAccountId).orElseThrow(FinancialAccountUseCase::notFound);
        return repository.listReconciliations(accountId, financialAccountId).stream().map(r -> view(accountId, r, false)).toList();
    }

    @Override
    @Transactional
    public ReconciliationView explain(Long accountId, Long financialAccountId, Long reconciliationId, String causeCode, String note) {
        var user = ctx.user();
        ctx.admin(accountId);
        String cause = ReconciliationRules.requireCause(causeCode);
        if (note == null || note.isBlank() || note.length() > 1000) {
            throw new BusinessRuleViolationException("RECONCILIATION_NOTE_REQUIRED", "note is required (max 1000 characters).");
        }
        ctx.lockAccountShared(accountId);
        repository.lockFinancialAccounts(accountId, List.of(financialAccountId));
        ReconRow row = find(accountId, financialAccountId, reconciliationId);
        switch (row.status()) {
            case "DIFFERENCE_EXPLAINED" -> {
                if (cause.equals(row.causeCode()) && note.trim().equals(row.note())) {
                    return view(accountId, row, true);
                }
                throw new ConflictException("RECONCILIATION_ALREADY_EXPLAINED", "The reconciliation was already explained with a different cause or note.");
            }
            case "CANCELLED" -> throw new ConflictException("RECONCILIATION_CANCELLED", "The reconciliation is cancelled.");
            case "MATCHED" -> throw new BusinessRuleViolationException("RECONCILIATION_NOT_OPEN", "There is no difference to explain.");
            default -> {
            }
        }
        repository.explainReconciliation(accountId, reconciliationId, cause, note.trim(), user.userId());
        ReconRow updated = find(accountId, financialAccountId, reconciliationId);
        ctx.audit("BALANCE_RECONCILIATION_EXPLAINED", "BALANCE_RECONCILIATION", reconciliationId, accountId, map("causeCode", cause),
                map("status", row.status()), map("status", updated.status(), "causeCode", cause));
        return view(accountId, updated, false);
    }

    @Override
    @Transactional
    public ReconciliationView cancel(Long accountId, Long financialAccountId, Long reconciliationId, String reason) {
        var user = ctx.user();
        ctx.admin(accountId);
        ctx.lockAccountShared(accountId);
        repository.lockFinancialAccounts(accountId, List.of(financialAccountId));
        ReconRow row = find(accountId, financialAccountId, reconciliationId);
        if ("CANCELLED".equals(row.status())) {
            return view(accountId, row, true);
        }
        String why = reason == null || reason.isBlank() ? "cancelled" : reason.trim();
        repository.cancelReconciliation(accountId, reconciliationId, why, user.userId());
        ReconRow updated = find(accountId, financialAccountId, reconciliationId);
        ctx.audit("BALANCE_RECONCILIATION_CANCELLED", "BALANCE_RECONCILIATION", reconciliationId, accountId, map("reason", why), map("status", row.status()), map("status", updated.status()));
        return view(accountId, updated, false);
    }

    private ReconRow find(Long accountId, Long financialAccountId, Long id) {
        return repository.findReconciliation(accountId, financialAccountId, id).orElseThrow(() -> new NotFoundException("RECONCILIATION_NOT_FOUND", "Reconciliation was not found."));
    }

    private boolean stale(Long accountId, ReconRow r) {
        if ("CANCELLED".equals(r.status())) {
            return false;
        }
        FaRow fa = repository.findFinancialAccount(accountId, r.financialAccountId()).orElse(null);
        OpeningRow opening = repository.activeOpening(accountId, r.financialAccountId()).orElse(null);
        if (fa == null || opening == null || r.asOf().isBefore(opening.balanceDate())) {
            return true;
        }
        var keys = repository.movementKeys(accountId, r.financialAccountId(), BalanceService.domain(fa.kind()), opening.balanceDate(), r.asOf());
        var unassigned = balances.unassigned(accountId, BalanceService.domain(fa.kind()), opening.balanceDate(), r.asOf());
        String hash = ReconciliationRules.movementsHash(opening.id(), opening.balanceDate(), opening.amount(), r.asOf(), keys, unassigned.count(), unassigned.amount());
        return !Objects.equals(hash, r.movementsHash());
    }

    private ReconciliationView view(Long accountId, ReconRow r, boolean replayed) {
        return new ReconciliationView(r.id(), r.financialAccountId(), r.asOf(), r.declared(), r.computed(), r.difference(), r.unassignedCount(), r.unassignedAmount(),
                ReconciliationRules.differenceAfterUnassigned(r.difference(), r.unassignedAmount()), r.status(), r.causeCode(), r.note(), r.completeness(),
                warnings(r.structuralJson()), warnings(r.dataJson()), stale(accountId, r), r.createdAt(), replayed, warnings(r.limitationsJson()));
    }

    private static String json(List<Warning> warnings) {
        try {
            return JSON.writeValueAsString(warnings);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static List<Warning> warnings(String json) {
        try {
            return JSON.readValue(json, new TypeReference<List<Warning>>() {
            });
        } catch (Exception ex) {
            throw new IllegalStateException("Stored warnings are not readable.", ex);
        }
    }
}
