package com.easyfinance.receivables.application.usecase;

import com.easyfinance.receivables.application.command.ReceivableCommands.CancelReceivable;
import com.easyfinance.receivables.application.command.ReceivableCommands.CreateReceivable;
import com.easyfinance.receivables.application.command.ReceivableCommands.UpdateReceivable;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.ReceivablesPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.CounterpartyRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.MovementRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableFilter;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReferencePort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.RowPage;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.TermsRepositoryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.PageResult;
import com.easyfinance.receivables.application.response.ReceivableResponses.ReceivableResult;
import com.easyfinance.receivables.application.response.ReceivableResponses.ReceivableView;
import com.easyfinance.receivables.application.service.Amounts;
import com.easyfinance.receivables.application.service.CanonicalRequest;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.application.service.IdempotencyService.Claim;
import com.easyfinance.receivables.application.service.LedgerPlanner;
import com.easyfinance.receivables.application.service.MovementRules;
import com.easyfinance.receivables.application.service.PreviewHasher;
import com.easyfinance.receivables.application.service.ReceivableAccess;
import com.easyfinance.receivables.application.service.ReceivableAuditor;
import com.easyfinance.receivables.application.service.ReceivableViews;
import com.easyfinance.receivables.application.service.ReceivablesClock;
import com.easyfinance.receivables.application.service.TermsRules;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.LedgerMath;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.receivables.domain.TermsRecord;
import com.easyfinance.receivables.domain.TermsScope;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Receivables: creation (receivable + origin movement + optional original terms, one transaction), metadata, listing and cancellation. */
@Service
public class ReceivableUseCase implements ReceivablesPort {

    private final ReceivableAccess access;
    private final ReceivableRepositoryPort receivables;
    private final CounterpartyRepositoryPort counterparties;
    private final MovementRepositoryPort movements;
    private final TermsRepositoryPort terms;
    private final ReferencePort references;
    private final IdempotencyService idempotency;
    private final ReceivableAuditor auditor;
    private final MovementRules movementRules;
    private final TermsRules termsRules;
    private final LedgerPlanner planner;
    private final ReceivableViews views;
    private final ReceivablesClock clock;

    public ReceivableUseCase(ReceivableAccess access, ReceivableRepositoryPort receivables, CounterpartyRepositoryPort counterparties,
                             MovementRepositoryPort movements, TermsRepositoryPort terms, ReferencePort references, IdempotencyService idempotency,
                             ReceivableAuditor auditor, MovementRules movementRules, TermsRules termsRules, LedgerPlanner planner,
                             ReceivableViews views, ReceivablesClock clock) {
        this.access = access;
        this.receivables = receivables;
        this.counterparties = counterparties;
        this.movements = movements;
        this.terms = terms;
        this.references = references;
        this.idempotency = idempotency;
        this.auditor = auditor;
        this.movementRules = movementRules;
        this.termsRules = termsRules;
        this.planner = planner;
        this.views = views;
        this.clock = clock;
    }

    @Override
    @Transactional
    public ReceivableResult create(CreateReceivable c) {
        CurrentUser user = access.writer(c.accountId());
        String name = requiredName(c.name());
        String description = limited(c.description(), 500, "DESCRIPTION_TOO_LONG");
        String notes = limited(c.notes(), 1000, "NOTES_TOO_LONG");
        BigDecimal reported = reported(c.reportedOriginalPrincipal());
        PriorRecoveryEvidence evidence = c.priorRecoveryEvidence() == null ? PriorRecoveryEvidence.NONE : c.priorRecoveryEvidence();
        requireEvidenceConsistent(evidence, reported);
        PartialDate originated = PartialDate.of(c.originatedDate(), c.originatedPrecision());
        if (originated.isFuture(clock.today())) {
            throw new BusinessRuleViolationException("ORIGINATED_DATE_FUTURE", "The origination date cannot be in the future.");
        }
        if (c.origin() == null) {
            throw new BusinessRuleViolationException("ORIGIN_REQUIRED", "The origin movement (OPENING_BALANCE or DISBURSEMENT) is required.");
        }
        CanonicalRequest origin = CanonicalRequest.of("ORIGIN");
        PreviewHasher.specInto(origin, c.origin());
        CanonicalRequest initialTerms = null;
        if (c.initialTerms() != null) {
            initialTerms = CanonicalRequest.of("TERMS");
            PreviewHasher.termsInto(initialTerms, c.initialTerms());
        }
        String hash = CanonicalRequest.of("CREATE_RECEIVABLE").put("accountId", c.accountId()).put("counterpartyId", c.counterpartyId())
                .put("ownerParticipantId", c.ownerParticipantId()).put("name", name).put("description", description).put("notes", notes)
                .money("reportedOriginalPrincipal", reported).put("priorRecoveryEvidence", evidence).put("originatedDate", originated.date())
                .put("originatedPrecision", originated.precision()).nested("origin", origin).nested("initialTerms", initialTerms).sha256();
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.CREATE_RECEIVABLE, c.idempotencyKey(), hash, user.userId());
        if (claim.replay()) {
            return new ReceivableResult(views.detail(receivables.find(c.accountId(), claim.resourceId()).orElseThrow()), true);
        }
        // lock order: claim -> counterparty (FOR SHARE) -> new receivable row
        CounterpartyRecord counterparty = counterparties.lockForShare(c.accountId(), c.counterpartyId())
                .orElseThrow(() -> new NotFoundException("COUNTERPARTY_NOT_FOUND", "Counterparty was not found."));
        if (counterparty.status() != CounterpartyStatus.ACTIVE) {
            throw new BusinessRuleViolationException("COUNTERPARTY_INACTIVE", "The counterparty is inactive.");
        }
        if (c.ownerParticipantId() == null || !references.participantActiveInAccount(c.accountId(), c.ownerParticipantId())) {
            throw new BusinessRuleViolationException("PARTICIPANT_NOT_ACTIVE", "The owner is not an active participant of the account.");
        }
        MovementRecord originDraft = movementRules.draft(c.accountId(), null, c.origin(), Set.of(MovementType.OPENING_BALANCE, MovementType.DISBURSEMENT), null);
        TermsRecord termsDraft = null;
        if (c.initialTerms() != null) {
            if (c.initialTerms().scope() != TermsScope.ORIGINAL || c.initialTerms().replacesVersionId() != null) {
                throw new BusinessRuleViolationException("TERMS_INVALID", "The initial terms of a receivable are the ORIGINAL ones and replace nothing.");
            }
            termsDraft = termsRules.draft(c.accountId(), null, c.initialTerms());
        }
        LedgerMath.Aggregates a = LedgerMath.aggregates(List.of(originDraft.toEntry()));
        ReceivableRecord saved = receivables.insert(new ReceivableRecord(null, c.accountId(), c.counterpartyId(), c.ownerParticipantId(), name, description, notes,
                a.derivedState(), reported, evidence, originated, a.opening(), a.disbursed(), a.recovered(), a.interest(), a.outstanding(), 1,
                null, null, null, null), user.userId());
        MovementRecord movement = movements.insert(withReceivable(originDraft, saved.id()), user.userId());
        TermsRecord savedTerms = null;
        if (termsDraft != null) {
            savedTerms = terms.insert(termsRules.complete(new TermsRecord(null, c.accountId(), saved.id(), 0, 0, TermsScope.ORIGINAL, termsDraft.scheduleKind(),
                    termsDraft.agreedInstallmentCount(), termsDraft.installmentAmount(), termsDraft.periodicity(), termsDraft.interestPolicy(),
                    termsDraft.statedPeriodicRate(), termsDraft.effective(), termsDraft.reason(), termsDraft.notes(), termsDraft.status(), null, null, null, null),
                    1, 0, TermsScope.ORIGINAL), user.userId());
        }
        auditor.record(ReceivableAuditor.RECEIVABLE_CREATED, "RECEIVABLE", saved.id(), c.accountId(), user,
                ReceivableAuditor.map("receivableId", saved.id(), "counterpartyId", c.counterpartyId(), "originMovementId", movement.id(),
                        "originType", movement.type()),
                null, ReceivableAuditor.map("state", saved.state(), "openingPrincipal", saved.openingPrincipal(),
                        "disbursedPrincipalRegistered", saved.disbursedPrincipalRegistered(), "principalOutstanding", saved.principalOutstanding()));
        auditor.record(ReceivableAuditor.MOVEMENT_REGISTERED, "RECEIVABLE_MOVEMENT", movement.id(), c.accountId(), user,
                ReceivableAuditor.map("receivableId", saved.id(), "movementType", movement.type(), "capitalAmount", movement.capitalAmount(),
                        "cashEffect", movement.cashEffect(), "datePrecision", movement.when().precision()),
                ReceivableAuditor.map("principalOutstanding", BigDecimal.ZERO), ReceivableAuditor.map("principalOutstanding", saved.principalOutstanding()));
        if (savedTerms != null) {
            auditor.record(ReceivableAuditor.TERMS_REGISTERED, "RECEIVABLE_TERMS", savedTerms.id(), c.accountId(), user,
                    ReceivableAuditor.map("receivableId", saved.id(), "versionNumber", savedTerms.versionNumber(), "scope", savedTerms.scope()), null,
                    ReceivableAuditor.map("scheduleKind", savedTerms.scheduleKind(), "interestPolicy", savedTerms.interestPolicy()));
        }
        idempotency.complete(claim, ResourceType.RECEIVABLE, saved.id());
        return new ReceivableResult(views.detail(receivables.find(c.accountId(), saved.id()).orElseThrow()), false);
    }

    @Override
    @Transactional(readOnly = true)
    public ReceivableView get(Long accountId, Long receivableId) {
        access.reader(accountId);
        return views.detail(receivables.find(accountId, receivableId).orElseThrow(NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ReceivableView> list(Long accountId, ReceivableState state, Long counterpartyId, String sort, boolean descending, Integer page, Integer size) {
        access.reader(accountId);
        PageQuery paging = PageQuery.of(page, size);
        RowPage<ReceivableRecord> rows = receivables.list(new ReceivableFilter(accountId, state, counterpartyId, sort, descending, paging.page(), paging.size()));
        Map<Long, String> names = receivables.counterpartyNames(accountId, rows.items().stream().map(ReceivableRecord::counterpartyId).collect(Collectors.toSet()));
        List<ReceivableView> items = rows.items().stream().map(r -> views.listItem(r, names.get(r.counterpartyId()))).toList();
        int totalPages = (int) ((rows.total() + paging.size() - 1) / paging.size());
        return new PageResult<>(items, paging.page(), paging.size(), rows.total(), totalPages);
    }

    /** PATCH of metadata. Locked, compared field by field; an effective no-op writes nothing and audits nothing (it is not "idempotent by method"). */
    @Override
    @Transactional
    public ReceivableView update(UpdateReceivable u) {
        CurrentUser user = access.writer(u.accountId());
        ReceivableRecord current = receivables.lockForUpdate(u.accountId(), u.receivableId()).orElseThrow(NOT_FOUND);
        if (current.isCancelled()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CANCELLED", "The receivable is cancelled.");
        }
        String name = u.name() == null ? current.name() : requiredName(u.name());
        String description = u.description() == null ? current.description() : limited(u.description(), 500, "DESCRIPTION_TOO_LONG");
        String notes = u.notes() == null ? current.notes() : limited(u.notes(), 1000, "NOTES_TOO_LONG");
        BigDecimal reported = current.reportedOriginalPrincipal();
        PriorRecoveryEvidence evidence = current.priorRecoveryEvidence();
        if (u.clearReportedOriginalPrincipal()) {
            if (u.reportedOriginalPrincipal() != null || (u.priorRecoveryEvidence() != null && u.priorRecoveryEvidence() != PriorRecoveryEvidence.NONE)) {
                throw new BusinessRuleViolationException("REPORTED_ORIGINAL_INVALID", "Cannot clear and set the reported original principal in the same request.");
            }
            reported = null;
            evidence = PriorRecoveryEvidence.NONE;
        } else {
            if (u.reportedOriginalPrincipal() != null) {
                reported = reported(u.reportedOriginalPrincipal());
            }
            if (u.priorRecoveryEvidence() != null) {
                evidence = u.priorRecoveryEvidence();
            }
        }
        requireEvidenceConsistent(evidence, reported);
        boolean unchanged = name.equals(current.name()) && Objects.equals(description, current.description()) && Objects.equals(notes, current.notes())
                && sameMoney(reported, current.reportedOriginalPrincipal()) && evidence == current.priorRecoveryEvidence();
        if (unchanged) {
            return views.detail(current);
        }
        ReceivableRecord updated = current.withMetadata(name, description, notes, reported, evidence);
        receivables.updateMetadata(updated, user.userId());
        auditor.record(ReceivableAuditor.RECEIVABLE_UPDATED, "RECEIVABLE", current.id(), u.accountId(), user,
                ReceivableAuditor.map("receivableId", current.id()),
                ReceivableAuditor.map("name", current.name(), "description", current.description(), "notes", current.notes(),
                        "reportedOriginalPrincipal", current.reportedOriginalPrincipal(), "priorRecoveryEvidence", current.priorRecoveryEvidence()),
                ReceivableAuditor.map("name", name, "description", description, "notes", notes, "reportedOriginalPrincipal", reported,
                        "priorRecoveryEvidence", evidence));
        return views.detail(receivables.find(u.accountId(), u.receivableId()).orElseThrow());
    }

    /** Cancels the receivable: only without active collections; the origin movements are cancelled in cascade (kind RECEIVABLE) and the aggregates reset to zero. */
    @Override
    @Transactional
    public ReceivableResult cancel(CancelReceivable c) {
        CurrentUser user = access.writer(c.accountId());
        String reason = MovementRules.requiredReason(c.reason());
        String hash = CanonicalRequest.of("CANCEL_RECEIVABLE").put("accountId", c.accountId()).put("receivableId", c.receivableId()).put("reason", reason).sha256();
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.CANCEL_RECEIVABLE, c.idempotencyKey(), hash, user.userId());
        if (claim.replay()) {
            return new ReceivableResult(views.detail(receivables.find(c.accountId(), claim.resourceId()).orElseThrow()), true);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        if (rec.isCancelled()) {
            throw new ConflictException("RECEIVABLE_ALREADY_CANCELLED", "The receivable is already cancelled.");
        }
        List<MovementRecord> active = movements.findActive(c.accountId(), c.receivableId());
        planner.requireConsistent(rec, active);
        if (active.stream().anyMatch(m -> m.type() == MovementType.COLLECTION)) {
            throw new BusinessRuleViolationException("RECEIVABLE_HAS_ACTIVE_COLLECTIONS", "Cancel the collections first.");
        }
        for (MovementRecord m : active) {
            movements.cancel(c.accountId(), m.id(), CancelKind.RECEIVABLE, reason, user.userId());
        }
        receivables.markCancelled(c.accountId(), c.receivableId(), reason, user.userId());
        auditor.record(ReceivableAuditor.RECEIVABLE_CANCELLED, "RECEIVABLE", rec.id(), c.accountId(), user,
                ReceivableAuditor.map("receivableId", rec.id(), "cancelledMovements", active.size()),
                ReceivableAuditor.map("state", rec.state(), "principalOutstanding", rec.principalOutstanding()),
                ReceivableAuditor.map("state", ReceivableState.CANCELLED, "principalOutstanding", BigDecimal.ZERO));
        idempotency.complete(claim, ResourceType.RECEIVABLE, rec.id());
        return new ReceivableResult(views.detail(receivables.find(c.accountId(), c.receivableId()).orElseThrow()), false);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static final java.util.function.Supplier<NotFoundException> NOT_FOUND = () -> new NotFoundException("RECEIVABLE_NOT_FOUND", "Receivable was not found.");

    static MovementRecord withReceivable(MovementRecord m, Long receivableId) {
        return new MovementRecord(m.id(), m.accountId(), receivableId, m.type(), m.capitalAmount(), m.interestAmount(), m.when(), m.cashEffect(),
                m.cashNoneReason(), m.reference(), m.paymentMethodId(), m.participantId(), m.status(), m.cancelKind(), m.cancelledAt(), m.cancelReason(),
                m.replacesMovementId(), m.notes(), m.createdAt());
    }

    private static String requiredName(String value) {
        String name = CanonicalRequest.text(value);
        if (name == null || name.length() > 150) {
            throw new BusinessRuleViolationException("RECEIVABLE_NAME_INVALID", "The receivable name is required (at most 150 characters).");
        }
        return name;
    }

    private static String limited(String value, int max, String code) {
        String text = CanonicalRequest.text(value);
        if (text != null && text.length() > max) {
            throw new BusinessRuleViolationException(code, "The text is too long.");
        }
        return text;
    }

    private static BigDecimal reported(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal money = Amounts.money(value, "reportedOriginalPrincipal");
        if (money.signum() <= 0) {
            throw new BusinessRuleViolationException("REPORTED_ORIGINAL_INVALID", "The reported original principal must be greater than zero.");
        }
        return money;
    }

    private static void requireEvidenceConsistent(PriorRecoveryEvidence evidence, BigDecimal reported) {
        if (evidence != PriorRecoveryEvidence.NONE && reported == null) {
            throw new BusinessRuleViolationException("PRIOR_RECOVERY_EVIDENCE_REQUIRES_REPORTED_ORIGINAL",
                    "Declaring evidence of a prior recovery needs the reported original principal.");
        }
    }

    private static boolean sameMoney(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
