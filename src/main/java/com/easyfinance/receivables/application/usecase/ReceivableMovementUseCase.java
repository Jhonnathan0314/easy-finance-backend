package com.easyfinance.receivables.application.usecase;

import com.easyfinance.receivables.application.command.ReceivableCommands.CancelMovement;
import com.easyfinance.receivables.application.command.ReceivableCommands.MovementSpec;
import com.easyfinance.receivables.application.command.ReceivableCommands.PreviewMovement;
import com.easyfinance.receivables.application.command.ReceivableCommands.RegisterMovement;
import com.easyfinance.receivables.application.command.ReceivableCommands.ReplaceMovement;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.ReceivableMovementsPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.MovementRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableRepositoryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.MovementResult;
import com.easyfinance.receivables.application.response.ReceivableResponses.MovementView;
import com.easyfinance.receivables.application.response.ReceivableResponses.PreviewResult;
import com.easyfinance.receivables.application.service.CanonicalRequest;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.application.service.IdempotencyService.Claim;
import com.easyfinance.receivables.application.service.LedgerPlanner;
import com.easyfinance.receivables.application.service.LedgerPlanner.Plan;
import com.easyfinance.receivables.application.service.MovementRules;
import com.easyfinance.receivables.application.service.PreviewHasher;
import com.easyfinance.receivables.application.service.ReceivableAccess;
import com.easyfinance.receivables.application.service.ReceivableAuditor;
import com.easyfinance.receivables.application.service.ReceivableViews;
import com.easyfinance.receivables.application.service.ReceivablesClock;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.CashReferenceGuardPort;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

/**
 * Ledger movements. Every write: authorize -> claim the idempotency key -> lock the receivable (FOR UPDATE) -> consistency guard ->
 * previewHash (when sent) -> business rules (re-evaluated even when the hash matches) -> movement + aggregates + audit, one transaction.
 * Persistence order never trips an immediate constraint: a replaced movement is cancelled BEFORE its replacement is inserted (frees the
 * partial unique index of the active opening balance), and the aggregates are rewritten in a single UPDATE that satisfies every CHECK.
 */
@Service
public class ReceivableMovementUseCase implements ReceivableMovementsPort {

    private static final String NOTICE_CASH = "The cash effect is recorded for a later integration; it is NOT included yet in the general cash flow or monthly summaries.";

    private final ReceivableAccess access;
    private final ReceivableRepositoryPort receivables;
    private final MovementRepositoryPort movements;
    private final IdempotencyService idempotency;
    private final ReceivableAuditor auditor;
    private final MovementRules rules;
    private final LedgerPlanner planner;
    private final PreviewHasher hasher;
    private final ReceivableViews views;
    private final ReceivablesClock clock;
    private final CashReferenceGuardPort referenceGuard;

    public ReceivableMovementUseCase(ReceivableAccess access, ReceivableRepositoryPort receivables, MovementRepositoryPort movements,
                                     IdempotencyService idempotency, ReceivableAuditor auditor, MovementRules rules, LedgerPlanner planner,
                                     PreviewHasher hasher, ReceivableViews views, ReceivablesClock clock, CashReferenceGuardPort referenceGuard) {
        this.referenceGuard = referenceGuard;
        this.access = access;
        this.receivables = receivables;
        this.movements = movements;
        this.idempotency = idempotency;
        this.auditor = auditor;
        this.rules = rules;
        this.planner = planner;
        this.hasher = hasher;
        this.views = views;
        this.clock = clock;
    }

    @Override
    @Transactional
    public MovementResult register(RegisterMovement c) {
        CurrentUser user = access.writer(c.accountId());
        CanonicalRequest request = CanonicalRequest.of("REGISTER_MOVEMENT").put("accountId", c.accountId()).put("receivableId", c.receivableId());
        PreviewHasher.specInto(request, c.spec());
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.REGISTER_MOVEMENT, c.idempotencyKey(), request.sha256(), user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), c.receivableId(), claim);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        List<MovementRecord> active = movements.findActive(c.accountId(), c.receivableId());
        planner.requireConsistent(rec, active);
        requireFreshPreview(c.previewHash(), hasher.hash(rec, "REGISTER", null, c.spec(), null));
        MovementRecord draft = rules.draft(c.accountId(), rec.id(), c.spec(), Set.of(MovementType.DISBURSEMENT, MovementType.COLLECTION), null);
        requireOwnFinancialAccount(c.accountId(), user, draft);
        requireReferenceCapacity(c.accountId(), draft, null, true);
        Plan plan = planner.planRegister(rec, active, draft);
        MovementRecord saved = movements.insert(draft, user.userId());
        receivables.updateLedger(c.accountId(), rec.id(), plan.aggregates(), plan.state(), user.userId());
        auditor.record(ReceivableAuditor.MOVEMENT_REGISTERED, "RECEIVABLE_MOVEMENT", saved.id(), c.accountId(), user, movementMetadata(saved),
                ReceivableAuditor.map("state", rec.state(), "principalOutstanding", rec.principalOutstanding()),
                ReceivableAuditor.map("state", plan.state(), "principalOutstanding", plan.aggregates().outstanding()));
        idempotency.complete(claim, ResourceType.RECEIVABLE_MOVEMENT, saved.id());
        return new MovementResult(ReceivableViews.movement(saved), null, views.detail(receivables.find(c.accountId(), rec.id()).orElseThrow()), plan.warnings(), false);
    }

    private void requireOwnFinancialAccount(Long accountId, CurrentUser user, MovementRecord m) {
        access.requireOwnFinancialAccount(accountId, user, m.cashEffect(), m.paymentMethodId(), m.when() == null ? null : m.when().date());
    }

    /**
     * EF-09 integrity: the ACTIVE movements that point to the same expense / income (ALREADY_RECORDED_ELSEWHERE) cannot add up to more than its amount. Money lent
     * (DISBURSEMENT) counts its capital against an EF_EXPENSE; a collection counts capital + interest against an EF_INCOME. Locks the record FOR UPDATE after the
     * receivable row (order: receivable -> record). The movement being replaced is excluded (it is still ACTIVE here).
     */
    private void requireReferenceCapacity(Long accountId, MovementRecord draft, Long replacedMovementId, boolean lock) {
        var ref = draft.reference();
        if (ref == null || ref.recordId() == null || draft.cashEffect() != CashEffect.NONE) {
            return;
        }
        CashReferenceGuardPort.RecordKind kind;
        java.math.BigDecimal adding;
        if (draft.type() == MovementType.DISBURSEMENT && ref.kind() == CashReferenceKind.EF_EXPENSE) {
            kind = CashReferenceGuardPort.RecordKind.EXPENSE;
            adding = draft.capitalAmount();
        } else if (draft.type() == MovementType.COLLECTION && ref.kind() == CashReferenceKind.EF_INCOME) {
            kind = CashReferenceGuardPort.RecordKind.INCOME;
            adding = draft.capitalAmount().add(draft.interestAmount());
        } else {
            return;                          // combinations the classification never reads (e.g. a collection pointing to an expense)
        }
        if (lock) {
            referenceGuard.requireCapacity(accountId, kind, ref.recordId(), adding, replacedMovementId);
        } else {
            referenceGuard.previewCapacity(accountId, kind, ref.recordId(), adding, replacedMovementId);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PreviewResult preview(PreviewMovement c) {
        access.reader(c.accountId());
        ReceivableRecord rec = receivables.find(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        List<MovementRecord> active = movements.findActive(c.accountId(), c.receivableId());
        Plan plan;
        String hash;
        if (c.targetMovementId() == null) {
            MovementRecord draft = rules.draft(c.accountId(), rec.id(), c.spec(), Set.of(MovementType.DISBURSEMENT, MovementType.COLLECTION), null);
            requireReferenceCapacity(c.accountId(), draft, null, false);
            plan = planner.planRegister(rec, active, draft);
            hash = hasher.hash(rec, "REGISTER", null, c.spec(), null);
        } else {
            String reason = MovementRules.requiredReason(c.reason());
            MovementRecord target = movements.find(c.accountId(), c.receivableId(), c.targetMovementId()).orElseThrow(MOVEMENT_NOT_FOUND);
            requireReplaceable(rec, target);
            MovementRecord draft = rules.draft(c.accountId(), rec.id(), c.spec(), Set.of(target.type()), target.id());
            requireReferenceCapacity(c.accountId(), draft, target.id(), false);
            plan = planner.planReplace(rec, active, target, draft);
            hash = hasher.hash(rec, "REPLACE", target.id(), c.spec(), reason);
        }
        boolean cash = c.spec().cashEffect() != null && c.spec().cashEffect() != CashEffect.NONE;
        return new PreviewResult(true, plan.aggregates().outstanding(), plan.state(), plan.warnings(), cash ? NOTICE_CASH : null, hash, rec.ledgerRevision(), clock.now());
    }

    @Override
    @Transactional
    public MovementResult cancel(CancelMovement c) {
        CurrentUser user = access.writer(c.accountId());
        String reason = MovementRules.requiredReason(c.reason());
        String hash = CanonicalRequest.of("CANCEL_MOVEMENT").put("accountId", c.accountId()).put("receivableId", c.receivableId())
                .put("movementId", c.movementId()).put("reason", reason).sha256();
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.CANCEL_MOVEMENT, c.idempotencyKey(), hash, user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), c.receivableId(), claim);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        MovementRecord target = movements.find(c.accountId(), c.receivableId(), c.movementId()).orElseThrow(MOVEMENT_NOT_FOUND);
        List<MovementRecord> active = movements.findActive(c.accountId(), c.receivableId());
        planner.requireConsistent(rec, active);
        requireOwnFinancialAccount(c.accountId(), user, target);
        Plan plan = planner.planCancel(rec, active, target);
        movements.cancel(c.accountId(), target.id(), CancelKind.CANCEL, reason, user.userId());
        receivables.updateLedger(c.accountId(), rec.id(), plan.aggregates(), plan.state(), user.userId());
        auditor.record(ReceivableAuditor.MOVEMENT_CANCELLED, "RECEIVABLE_MOVEMENT", target.id(), c.accountId(), user, movementMetadata(target),
                ReceivableAuditor.map("state", rec.state(), "principalOutstanding", rec.principalOutstanding()),
                ReceivableAuditor.map("state", plan.state(), "principalOutstanding", plan.aggregates().outstanding()));
        idempotency.complete(claim, ResourceType.RECEIVABLE_MOVEMENT, target.id());
        return new MovementResult(ReceivableViews.movement(movements.find(c.accountId(), c.receivableId(), target.id()).orElseThrow()), null,
                views.detail(receivables.find(c.accountId(), rec.id()).orElseThrow()), plan.warnings(), false);
    }

    @Override
    @Transactional
    public MovementResult replace(ReplaceMovement c) {
        CurrentUser user = access.writer(c.accountId());
        String reason = MovementRules.requiredReason(c.reason());
        CanonicalRequest request = CanonicalRequest.of("REPLACE_MOVEMENT").put("accountId", c.accountId()).put("receivableId", c.receivableId())
                .put("movementId", c.movementId()).put("reason", reason);
        PreviewHasher.specInto(request, c.spec());
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.REPLACE_MOVEMENT, c.idempotencyKey(), request.sha256(), user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), c.receivableId(), claim);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        MovementRecord target = movements.find(c.accountId(), c.receivableId(), c.movementId()).orElseThrow(MOVEMENT_NOT_FOUND);
        List<MovementRecord> active = movements.findActive(c.accountId(), c.receivableId());
        planner.requireConsistent(rec, active);
        requireFreshPreview(c.previewHash(), hasher.hash(rec, "REPLACE", target.id(), c.spec(), reason));
        requireReplaceable(rec, target);
        MovementRecord draft = rules.draft(c.accountId(), rec.id(), c.spec(), Set.of(target.type()), target.id());
        requireOwnFinancialAccount(c.accountId(), user, target);
        requireOwnFinancialAccount(c.accountId(), user, draft);
        requireReferenceCapacity(c.accountId(), draft, target.id(), true);
        Plan plan = planner.planReplace(rec, active, target, draft);
        // order matters: cancel first (frees the unique active opening balance and satisfies the replacement guard), then insert
        movements.cancel(c.accountId(), target.id(), CancelKind.REPLACE, reason, user.userId());
        MovementRecord saved = movements.insert(draft, user.userId());
        receivables.updateLedger(c.accountId(), rec.id(), plan.aggregates(), plan.state(), user.userId());
        auditor.record(ReceivableAuditor.MOVEMENT_REPLACED, "RECEIVABLE_MOVEMENT", saved.id(), c.accountId(), user,
                ReceivableAuditor.map("receivableId", rec.id(), "replacedMovementId", target.id(), "movementType", saved.type(),
                        "replacedCapitalAmount", target.capitalAmount(), "replacedInterestAmount", target.interestAmount(),
                        "capitalAmount", saved.capitalAmount(), "interestAmount", saved.interestAmount(), "cashEffect", saved.cashEffect(), "reason", reason),
                ReceivableAuditor.map("state", rec.state(), "principalOutstanding", rec.principalOutstanding()),
                ReceivableAuditor.map("state", plan.state(), "principalOutstanding", plan.aggregates().outstanding()));
        idempotency.complete(claim, ResourceType.RECEIVABLE_MOVEMENT, saved.id());
        return new MovementResult(ReceivableViews.movement(saved), ReceivableViews.movement(movements.find(c.accountId(), c.receivableId(), target.id()).orElseThrow()),
                views.detail(receivables.find(c.accountId(), rec.id()).orElseThrow()), plan.warnings(), false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MovementView> list(Long accountId, Long receivableId) {
        access.reader(accountId);
        receivables.find(accountId, receivableId).orElseThrow(NOT_FOUND);
        return movements.findAll(accountId, receivableId).stream().map(ReceivableViews::movement).toList();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private MovementResult replay(Long accountId, Long receivableId, Claim claim) {
        MovementRecord movement = movements.find(accountId, receivableId, claim.resourceId()).orElseThrow(MOVEMENT_NOT_FOUND);
        MovementView replaced = movement.replacesMovementId() == null ? null
                : ReceivableViews.movement(movements.find(accountId, receivableId, movement.replacesMovementId()).orElseThrow());
        return new MovementResult(ReceivableViews.movement(movement), replaced, views.detail(receivables.find(accountId, receivableId).orElseThrow()), List.of(), true);
    }

    private static void requireFreshPreview(String sent, String current) {
        if (sent != null && !sent.equals(current)) {
            throw new ConflictException("RECEIVABLE_PREVIEW_STALE", "The receivable or the request changed since the preview; preview again.");
        }
    }

    private static void requireReplaceable(ReceivableRecord rec, MovementRecord target) {
        if (rec.isCancelled()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CANCELLED", "The receivable is cancelled.");
        }
        if (!target.isActive()) {
            throw new ConflictException("MOVEMENT_ALREADY_CANCELLED", "The movement is already cancelled.");
        }
    }

    private static java.util.Map<String, Object> movementMetadata(MovementRecord m) {
        return ReceivableAuditor.map("receivableId", m.receivableId(), "movementId", m.id(), "movementType", m.type(), "capitalAmount", m.capitalAmount(),
                "interestAmount", m.interestAmount(), "cashEffect", m.cashEffect(), "cashNoneReason", m.cashNoneReason(), "datePrecision", m.when().precision());
    }

    private static final java.util.function.Supplier<NotFoundException> NOT_FOUND = () -> new NotFoundException("RECEIVABLE_NOT_FOUND", "Receivable was not found.");
    private static final java.util.function.Supplier<NotFoundException> MOVEMENT_NOT_FOUND = () -> new NotFoundException("RECEIVABLE_MOVEMENT_NOT_FOUND", "Movement was not found.");
}
