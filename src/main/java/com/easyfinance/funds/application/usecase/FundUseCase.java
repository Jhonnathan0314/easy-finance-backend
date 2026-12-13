package com.easyfinance.funds.application.usecase;

import com.easyfinance.funds.application.port.out.FundRepositoryPort;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FaRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.FundRow;
import com.easyfinance.funds.application.port.out.FundRepositoryPort.HistoryRow;
import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.funds.application.response.FundViews.FundRenewalResult;
import com.easyfinance.funds.application.response.FundViews.FundTargetHistoryView;
import com.easyfinance.funds.application.service.FundAccess;
import com.easyfinance.funds.application.service.FundAccess.Actor;
import com.easyfinance.funds.application.service.FundAssembler;
import com.easyfinance.funds.application.service.FundAssembler.CycleMode;
import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundMath;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.FundTargetRules;
import com.easyfinance.funds.domain.FundTargetRules.Target;
import com.easyfinance.funds.domain.Hashes;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.easyfinance.liquidity.application.service.LiquidityContext.map;

/**
 * Fund lifecycle: create, edit, close / reopen / archive and RENEW (new goal / due date keeping every movement and the remaining balance, with a history of the previous targets).
 * Lock order: account row FOR SHARE -> idempotency key -> fund FOR UPDATE -> held financial account FOR SHARE. Rejections write and audit nothing (the audit is the last statement).
 */
@Service
public class FundUseCase {

    public record CreateFund(String name, FundKind kind, FundScope scope, Long ownerParticipantId, Long heldFinancialAccountId, BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision,
                             BigDecimal expectedAmount, Integer recurrenceMonths, String notes, String idempotencyKey) {
    }

    /** Null fields stay untouched; clearTarget removes the target amount and date (not allowed for RECURRING). */
    public record UpdateFund(Long version, String name, String notes, BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, BigDecimal expectedAmount, Integer recurrenceMonths, Boolean clearTarget, Long cardFinancialAccountId, Boolean clearCardFinancialAccount) {
    }

    public record RenewFund(BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, BigDecimal expectedAmount, Integer recurrenceMonths, String reason, String idempotencyKey) {
    }

    private final LiquidityContext ctx;
    private final FundAccess access;
    private final FundRepositoryPort repository;
    private final FundAssembler assembler;

    public FundUseCase(LiquidityContext ctx, FundAccess access, FundRepositoryPort repository, FundAssembler assembler) {
        this.ctx = ctx;
        this.access = access;
        this.repository = repository;
        this.assembler = assembler;
    }

    // ------------------------------------------------------------------------------------------------ create
    @Transactional
    public FundView create(Long accountId, CreateFund c) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(c.idempotencyKey());
        if (c.name() == null || c.name().isBlank() || c.name().trim().length() > 120) {
            throw new BusinessRuleViolationException("FUND_NAME_INVALID", "name is required (max 120 characters).");
        }
        if (c.kind() == null || c.scope() == null) {
            throw new BusinessRuleViolationException("FUND_FIELDS_REQUIRED", "kind and scope are required.");
        }
        if (c.notes() != null && c.notes().length() > 1000) {
            throw new BusinessRuleViolationException("FUND_NOTES_INVALID", "notes cannot exceed 1000 characters.");
        }
        String name = c.name().trim().replaceAll("\\s+", " ");
        Long owner;
        if (c.scope() == FundScope.FAMILY) {
            if (c.ownerParticipantId() != null) {
                throw new BusinessRuleViolationException("FUND_OWNER_INVALID", "A FAMILY fund has no owner.");
            }
            owner = null;
        } else {
            owner = c.ownerParticipantId() == null ? actor.participantId() : c.ownerParticipantId();
        }
        Target target = FundTargetRules.normalize(c.kind(), c.targetAmount(), c.targetDate(), c.targetDatePrecision(), c.expectedAmount(), c.recurrenceMonths(), ctx.today(), true);
        String hash = Hashes.sha256("fund|" + name.toLowerCase() + '|' + c.kind() + '|' + c.scope() + '|' + owner + '|' + c.heldFinancialAccountId() + '|' + target.amount() + '|' + target.date() + '|'
                + target.precision() + '|' + target.expectedAmount() + '|' + target.recurrenceMonths() + '|' + (c.notes() == null ? "" : c.notes()));

        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "FUND", key);
        FundRow existing = repository.fundByKey(accountId, key).orElse(null);
        if (existing != null) {
            if (!existing.requestHash().equals(hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return assembler.view(assembler.context(accountId, ctx.today(), CycleMode.account()), access.visible(accountId, existing.id(), actor), actor.viewer(), true);
        }
        if (!com.easyfinance.funds.domain.FundRules.canManage(actor.admin(), actor.participantId(), c.scope(), owner)) {
            throw new ForbiddenOperationException(FundAccess.OPERATION_NOT_ALLOWED, "Only an administrator can create FAMILY funds or funds owned by another participant.");
        }
        if (owner != null && !repository.isActiveMember(accountId, owner)) {
            throw new BusinessRuleViolationException("FUND_OWNER_INVALID", "ownerParticipantId must be an active participant of the account.");
        }
        if (c.heldFinancialAccountId() != null) {
            requireHeldAccount(accountId, actor, c.scope(), owner, c.heldFinancialAccountId());
        }
        String normalized = Hashes.normalizeName(name);
        if (repository.liveNameExists(accountId, normalized, null)) {
            throw new ConflictException("FUND_NAME_EXISTS", "There is already a fund with that name.");
        }
        FundRow created = repository.insertFund(accountId, name, normalized, c.kind(), c.scope(), owner, c.heldFinancialAccountId(), target.amount(), target.date(), target.precision(), target.recurrenceMonths(),
                target.expectedAmount(), c.notes() == null || c.notes().isBlank() ? null : c.notes().trim(), key, hash, actor.userId());
        ctx.audit("FUND_CREATED", "FUND", created.id(), accountId, map("kind", created.kind().name(), "scope", created.scope().name()), null, state(created));
        return assembler.view(assembler.context(accountId, ctx.today(), CycleMode.account()), created, actor.viewer(), false);
    }

    /** A held (dedicated) account must be an ACTIVE liquid financial account; MEMBERs must own it; an individual fund's account must belong to its owner. Locks the account FOR SHARE. */
    private void requireHeldAccount(Long accountId, Actor actor, FundScope scope, Long owner, Long financialAccountId) {
        repository.lockFinancialAccountShared(accountId, financialAccountId);
        FaRow fa = repository.findFinancialAccount(accountId, financialAccountId)
                .orElseThrow(() -> new BusinessRuleViolationException("FUND_HELD_ACCOUNT_INVALID", "The held financial account does not exist in this account."));
        if (!"ACTIVE".equals(fa.status()) || "CREDIT_CARD".equals(fa.kind())) {
            throw new BusinessRuleViolationException("FUND_HELD_ACCOUNT_INVALID", "The held financial account must be an active liquid account (not a credit card).");
        }
        if (!actor.admin() && !Objects.equals(fa.ownerParticipantId(), actor.participantId())) {
            throw new ForbiddenOperationException(FundAccess.FINANCIAL_ACCOUNT_NOT_ALLOWED, "A member can only hold a fund in a financial account it owns.");
        }
        if (scope == FundScope.INDIVIDUAL && !Objects.equals(fa.ownerParticipantId(), owner)) {
            throw new BusinessRuleViolationException("FUND_HELD_ACCOUNT_OWNER_MISMATCH", "The financial account that holds an individual fund must belong to the fund's owner.");
        }
    }

    // ------------------------------------------------------------------------------------------------ update
    @Transactional
    public FundView update(Long accountId, Long fundId, UpdateFund u) {
        Actor actor = access.writer(accountId);
        if (u.version() == null) {
            throw new BusinessRuleViolationException("FUND_VERSION_REQUIRED", "version is required (optimistic concurrency).");
        }
        ctx.lockAccountShared(accountId);
        FundRow fund = access.visibleLocked(accountId, fundId, actor);
        FundAccess.requireManage(actor, fund);
        if (fund.state() == FundState.ARCHIVED) {
            throw new BusinessRuleViolationException("FUND_NOT_ACTIVE", "An archived fund cannot be modified.");
        }
        if (fund.version() != u.version()) {
            throw new ConflictException("FUND_VERSION_CONFLICT", "The fund was modified by someone else (current version " + fund.version() + ").");
        }
        String name = fund.name();
        if (u.name() != null) {
            if (u.name().isBlank() || u.name().trim().length() > 120) {
                throw new BusinessRuleViolationException("FUND_NAME_INVALID", "name is required (max 120 characters).");
            }
            name = u.name().trim().replaceAll("\\s+", " ");
            if (repository.liveNameExists(accountId, Hashes.normalizeName(name), fundId)) {
                throw new ConflictException("FUND_NAME_EXISTS", "There is already a fund with that name.");
            }
        }
        String notes = fund.notes();
        if (u.notes() != null) {
            if (u.notes().length() > 1000) {
                throw new BusinessRuleViolationException("FUND_NOTES_INVALID", "notes cannot exceed 1000 characters.");
            }
            notes = u.notes().isBlank() ? null : u.notes().trim();
        }
        FundRow next = fund.withNameNotes(name, notes);
        boolean targetTouched = u.targetAmount() != null || u.targetDate() != null || u.targetDatePrecision() != null || u.expectedAmount() != null || u.recurrenceMonths() != null || Boolean.TRUE.equals(u.clearTarget());
        if (targetTouched) {
            Target t;
            if (Boolean.TRUE.equals(u.clearTarget())) {
                if (fund.kind() == FundKind.RECURRING) {
                    throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "The target of a RECURRING fund cannot be cleared; renew it instead.");
                }
                t = new Target(null, null, DatePrecision.NONE, null, null);
            } else {
                BigDecimal amount = u.targetAmount() != null ? u.targetAmount() : fund.kind() == FundKind.RECURRING ? null : fund.targetAmount();
                DatePrecision precision = u.targetDatePrecision() != null ? u.targetDatePrecision() : u.targetDate() != null ? DatePrecision.EXACT : fund.precision();
                LocalDate date = u.targetDate() != null ? u.targetDate() : precision == DatePrecision.NONE ? null : fund.targetDate();
                BigDecimal expected = u.expectedAmount() != null ? u.expectedAmount() : fund.expectedAmount();
                Integer months = u.recurrenceMonths() != null ? u.recurrenceMonths() : fund.recurrenceMonths();
                boolean dateChanged = !Objects.equals(date, fund.targetDate()) || precision != fund.precision();
                t = FundTargetRules.normalize(fund.kind(), amount, date, precision, expected, months, ctx.today(), dateChanged);
            }
            next = next.withTarget(t.amount(), t.date(), t.precision(), t.expectedAmount(), t.recurrenceMonths());
        }
        boolean cardChanged = false;
        if (u.cardFinancialAccountId() != null || Boolean.TRUE.equals(u.clearCardFinancialAccount())) {
            Long newCard = Boolean.TRUE.equals(u.clearCardFinancialAccount()) ? null : u.cardFinancialAccountId();
            if (newCard != null && Boolean.TRUE.equals(u.clearCardFinancialAccount())) {
                throw new BusinessRuleViolationException("FUND_CARD_ACCOUNT_INVALID", "cardFinancialAccountId and clearCardFinancialAccount are mutually exclusive.");
            }
            if (!Objects.equals(newCard, fund.cardFinancialAccountId())) {
                if (newCard != null) {
                    repository.lockFinancialAccountShared(accountId, newCard);
                    var card = repository.findFinancialAccount(accountId, newCard).orElseThrow(() -> new BusinessRuleViolationException("FUND_CARD_ACCOUNT_INVALID", "cardFinancialAccountId must be a credit card of the account."));
                    if (!"CREDIT_CARD".equals(card.kind())) {
                        throw new BusinessRuleViolationException("FUND_CARD_ACCOUNT_INVALID", "cardFinancialAccountId must be a credit card of the account.");
                    }
                    if (!actor.admin() && !Objects.equals(card.ownerParticipantId(), actor.participantId())) {
                        throw new com.easyfinance.shared.domain.ForbiddenOperationException(FundAccess.FINANCIAL_ACCOUNT_NOT_ALLOWED, "A member can only link a fund to a credit card it owns.");
                    }
                }
                if (repository.activeCardWithdrawals(accountId, fundId) > 0) {
                    throw new ConflictException("FUND_CARD_ACCOUNT_REFERENCED", "The fund has active withdrawals that reference card payments: cancel them before changing its card.");
                }
                next = next.withCard(newCard);
                cardChanged = true;
            }
        }
        boolean targetChanged = !sameTarget(fund, next);
        if (!targetChanged && !cardChanged && Objects.equals(name, fund.name()) && Objects.equals(notes, fund.notes())) {
            return assembler.view(assembler.context(accountId, ctx.today(), CycleMode.account()), fund, actor.viewer(), false);
        }
        BigDecimal balance = FundMath.balance(repository.activeFlows(accountId, fundId));
        FundRow saved = repository.saveFund(next, Hashes.normalizeName(name), actor.userId());
        if (targetChanged) {
            repository.insertHistory(accountId, fundId, "ADJUSTMENT", fund.renewalCount(), fund, saved, balance, null, null, null, actor.userId());
        }
        ctx.audit("FUND_UPDATED", "FUND", fundId, accountId, map("targetChanged", targetChanged), state(fund), state(saved));
        return assembler.view(assembler.context(accountId, ctx.today(), CycleMode.account()), saved, actor.viewer(), false);
    }

    private static boolean sameTarget(FundRow a, FundRow b) {
        return cmp(a.targetAmount(), b.targetAmount()) && Objects.equals(a.targetDate(), b.targetDate()) && a.precision() == b.precision() && cmp(a.expectedAmount(), b.expectedAmount())
                && Objects.equals(a.recurrenceMonths(), b.recurrenceMonths());
    }

    private static boolean cmp(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    // ------------------------------------------------------------------------------------------------ state changes
    /** action: CLOSE (ACTIVE -> CLOSED), REOPEN (CLOSED -> ACTIVE, keeps the balance), ARCHIVE (zero balance only, final). Repeating an applied action is a no-op that answers 200 with replayed=true. */
    @Transactional
    public FundView changeState(Long accountId, Long fundId, String action, String reason, boolean confirmReleaseBalance) {
        Actor actor = access.writer(accountId);
        if (reason != null && reason.length() > 500) {
            throw new BusinessRuleViolationException("FUND_REASON_INVALID", "reason cannot exceed 500 characters.");
        }
        ctx.lockAccountShared(accountId);
        FundRow fund = access.visibleLocked(accountId, fundId, actor);
        FundAccess.requireManage(actor, fund);
        FundState target = switch (action) {
            case "CLOSE" -> FundState.CLOSED;
            case "REOPEN" -> FundState.ACTIVE;
            default -> FundState.ARCHIVED;
        };
        CycleMode mode = CycleMode.account();
        if (fund.state() == target) {
            return assembler.view(assembler.context(accountId, ctx.today(), mode), fund, actor.viewer(), true);
        }
        if (fund.state() == FundState.ARCHIVED) {
            throw new BusinessRuleViolationException("FUND_NOT_ACTIVE", "An archived fund cannot change state.");
        }
        if (target == FundState.CLOSED && fund.state() != FundState.ACTIVE || target == FundState.ACTIVE && fund.state() != FundState.CLOSED) {
            throw new BusinessRuleViolationException("FUND_STATE_INVALID", "Invalid transition " + fund.state() + " -> " + target + ".");
        }
        BigDecimal balance = FundMath.balance(repository.activeFlows(accountId, fundId));
        if (target == FundState.ARCHIVED && balance.signum() != 0) {
            throw new BusinessRuleViolationException("FUND_BALANCE_NOT_ZERO", "A fund can only be archived with a zero balance: withdraw or use the remaining balance first.");
        }
        boolean releases = target == FundState.CLOSED && balance.signum() > 0;
        if (releases && (!confirmReleaseBalance || reason == null || reason.isBlank())) {
            throw new DetailedBusinessRuleViolationException("FUND_CLOSE_REQUIRES_CONFIRMATION", "Closing a fund with a positive balance stops reserving that money (it becomes free again): send confirmReleaseBalance=true and a reason. "
                    + "Movements and balance are kept and reopening restores the reserve.", List.of(new Detail("balance", balance.toPlainString())));
        }
        if (target == FundState.ACTIVE && fund.heldFinancialAccountId() != null) {
            repository.lockFinancialAccountShared(accountId, fund.heldFinancialAccountId());
        }
        FundRow saved = repository.saveFund(fund.withState(target), Hashes.normalizeName(fund.name()), actor.userId());
        String type = switch (action) {
            case "CLOSE" -> "FUND_CLOSED";
            case "REOPEN" -> "FUND_REOPENED";
            default -> "FUND_ARCHIVED";
        };
        ctx.audit(type, "FUND", fundId, accountId, releases ? map("reason", reason.trim(), "reserveReleased", true, "releasedBalance", balance) : map("reason", reason), state(fund), state(saved));
        return assembler.view(assembler.context(accountId, ctx.today(), mode), saved, actor.viewer(), false);
    }

    // ------------------------------------------------------------------------------------------------ renewal
    /**
     * Renews the goal / due date of an ACTIVE or CLOSED fund (a CLOSED one is reopened). Movements and the remaining balance are untouched; the previous target, the balance at the moment, the reason and the
     * author are kept in fund_target_history and renewalCount grows. Idempotent by idempotencyKey (replay 200 replayed=true, different content 409). Audited.
     */
    @Transactional
    public FundRenewalResult renew(Long accountId, Long fundId, RenewFund r) {
        Actor actor = access.writer(accountId);
        String key = LiquidityContext.requireKey(r.idempotencyKey());
        if (r.reason() != null && r.reason().length() > 500) {
            throw new BusinessRuleViolationException("FUND_REASON_INVALID", "reason cannot exceed 500 characters.");
        }
        ctx.lockAccountShared(accountId);
        repository.lockIdempotencyKey(accountId, "FUND_RENEW:" + fundId, key);
        FundRow fund = access.visibleLocked(accountId, fundId, actor);
        FundAccess.requireManage(actor, fund);
        Target t = FundTargetRules.normalize(fund.kind(), r.targetAmount(), r.targetDate(), r.targetDatePrecision(), r.expectedAmount(), r.recurrenceMonths(), ctx.today(), true);
        if (t.amount() == null || t.date() == null) {
            throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "A renewal requires a new target amount and a new target date.");
        }
        String hash = Hashes.sha256("renew|" + fundId + '|' + t.amount() + '|' + t.date() + '|' + t.precision() + '|' + t.expectedAmount() + '|' + t.recurrenceMonths() + '|' + (r.reason() == null ? "" : r.reason().trim()));
        CycleMode mode = CycleMode.account();
        HistoryRow prior = repository.historyByKey(accountId, fundId, key).orElse(null);
        if (prior != null) {
            if (!Objects.equals(prior.requestHash(), hash)) {
                throw new ConflictException("IDEMPOTENCY_KEY_REUSED", "The idempotencyKey was already used with a different request.");
            }
            return new FundRenewalResult(assembler.view(assembler.context(accountId, ctx.today(), mode), fund, actor.viewer(), true), FundAssembler.history(prior), true);
        }
        if (fund.state() == FundState.ARCHIVED) {
            throw new BusinessRuleViolationException("FUND_NOT_ACTIVE", "An archived fund cannot be renewed.");
        }
        if (fund.heldFinancialAccountId() != null) {
            repository.lockFinancialAccountShared(accountId, fund.heldFinancialAccountId());
        }
        BigDecimal balance = FundMath.balance(repository.activeFlows(accountId, fundId));
        FundRow next = fund.withTarget(t.amount(), t.date(), t.precision(), t.expectedAmount(), t.recurrenceMonths()).withState(FundState.ACTIVE).withRenewals(fund.renewalCount() + 1);
        FundRow saved = repository.saveFund(next, Hashes.normalizeName(fund.name()), actor.userId());
        HistoryRow history = repository.insertHistory(accountId, fundId, "RENEWAL", saved.renewalCount(), fund, saved, balance, r.reason() == null || r.reason().isBlank() ? null : r.reason().trim(), key, hash, actor.userId());
        ctx.audit("FUND_RENEWED", "FUND", fundId, accountId, map("renewalNumber", saved.renewalCount(), "balanceAtRenewal", balance, "reopened", fund.state() == FundState.CLOSED), state(fund), state(saved));
        return new FundRenewalResult(assembler.view(assembler.context(accountId, ctx.today(), mode), saved, actor.viewer(), false), FundAssembler.history(history), false);
    }

    @Transactional(readOnly = true)
    public List<FundTargetHistoryView> history(Long accountId, Long fundId) {
        Actor actor = access.reader(accountId);
        access.visible(accountId, fundId, actor);
        return repository.history(accountId, fundId).stream().map(FundAssembler::history).toList();
    }

    static Map<String, Object> state(FundRow f) {
        return map("name", f.name(), "kind", f.kind().name(), "scope", f.scope().name(), "ownerParticipantId", f.ownerParticipantId(), "heldFinancialAccountId", f.heldFinancialAccountId(), "state", f.state().name(),
                "targetAmount", f.targetAmount(), "targetDate", f.targetDate(), "targetDatePrecision", f.precision().name(), "expectedAmount", f.expectedAmount(), "recurrenceMonths", f.recurrenceMonths(),
                "renewalCount", f.renewalCount(), "version", f.version(), "cardFinancialAccountId", f.cardFinancialAccountId());
    }
}
