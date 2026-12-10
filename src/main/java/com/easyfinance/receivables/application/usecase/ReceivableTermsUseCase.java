package com.easyfinance.receivables.application.usecase;

import com.easyfinance.receivables.application.command.ReceivableCommands.RegisterTerms;
import com.easyfinance.receivables.application.command.ReceivableCommands.VoidTerms;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.ReceivableTermsPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.TermsRepositoryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.TermsResult;
import com.easyfinance.receivables.application.response.ReceivableResponses.TermsView;
import com.easyfinance.receivables.application.service.CanonicalRequest;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.application.service.IdempotencyService.Claim;
import com.easyfinance.receivables.application.service.MovementRules;
import com.easyfinance.receivables.application.service.PreviewHasher;
import com.easyfinance.receivables.application.service.ReceivableAccess;
import com.easyfinance.receivables.application.service.ReceivableAuditor;
import com.easyfinance.receivables.application.service.ReceivableViews;
import com.easyfinance.receivables.application.service.TermsRules;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.receivables.domain.TermsRecord;
import com.easyfinance.receivables.domain.TermsScope;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Versioned informational terms. Registration order = version_number; logical order = logical_position (0 ORIGINAL, 1..n amendments);
 * the CURRENT terms are the ACTIVE version with the highest logical position. A correction (replacesVersionId) voids the replaced version
 * and inherits ITS logical position, so correcting an old version never becomes a new current amendment. No schedule is ever derived.
 */
@Service
public class ReceivableTermsUseCase implements ReceivableTermsPort {

    private final ReceivableAccess access;
    private final ReceivableRepositoryPort receivables;
    private final TermsRepositoryPort terms;
    private final IdempotencyService idempotency;
    private final ReceivableAuditor auditor;
    private final TermsRules rules;

    public ReceivableTermsUseCase(ReceivableAccess access, ReceivableRepositoryPort receivables, TermsRepositoryPort terms, IdempotencyService idempotency,
                                  ReceivableAuditor auditor, TermsRules rules) {
        this.access = access;
        this.receivables = receivables;
        this.terms = terms;
        this.idempotency = idempotency;
        this.auditor = auditor;
        this.rules = rules;
    }

    @Override
    @Transactional
    public TermsResult register(RegisterTerms c) {
        CurrentUser user = access.writer(c.accountId());
        TermsRecord draft = rules.draft(c.accountId(), c.receivableId(), c.spec());
        CanonicalRequest request = CanonicalRequest.of("REGISTER_TERMS").put("accountId", c.accountId()).put("receivableId", c.receivableId());
        PreviewHasher.termsInto(request, c.spec());
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.REGISTER_TERMS, c.idempotencyKey(), request.sha256(), user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), c.receivableId(), claim);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        if (rec.isCancelled()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CANCELLED", "The receivable is cancelled.");
        }
        List<TermsRecord> all = terms.findAll(c.accountId(), c.receivableId());
        TermsScope scope = c.spec().scope();
        int position;
        TermsRecord replaced = null;
        if (c.spec().replacesVersionId() != null) {
            replaced = all.stream().filter(t -> t.id().equals(c.spec().replacesVersionId())).findFirst().orElseThrow(TERMS_NOT_FOUND);
            if (!replaced.isActive()) {
                throw new ConflictException("TERMS_ALREADY_VOIDED", "The version to correct is already voided.");
            }
            if (replaced.scope() != scope) {
                throw new BusinessRuleViolationException("TERMS_INVALID", "A correction keeps the scope of the version it replaces.");
            }
            position = replaced.logicalPosition();
        } else if (scope == TermsScope.ORIGINAL) {
            if (all.stream().anyMatch(t -> t.isActive() && t.scope() == TermsScope.ORIGINAL)) {
                throw new BusinessRuleViolationException("TERMS_ORIGINAL_ALREADY_EXISTS", "The receivable already has active original terms; correct them instead.");
            }
            position = 0;
        } else {
            position = all.stream().filter(TermsRecord::isActive).mapToInt(TermsRecord::logicalPosition).max().orElse(0) + 1;
            Optional<TermsRecord> current = ReceivableViews.currentTerms(all);
            if (current.isPresent() && draft.effective().provablyBefore(current.get().effective())) {
                throw new BusinessRuleViolationException("TERMS_EFFECTIVE_BEFORE_CURRENT",
                        "The new terms take effect before the current ones. Register it as a correction of the version it modifies.");
            }
        }
        if (replaced != null) {
            // void first: the partial unique index allows one ACTIVE version per logical position and the guard requires the same transaction
            terms.voidVersion(c.accountId(), replaced.id(), draft.reason(), user.userId());
        }
        int version = terms.maxVersionNumber(rec.id()) + 1;
        TermsRecord saved = terms.insert(rules.complete(draft, version, position, scope), user.userId());
        auditor.record(replaced == null ? ReceivableAuditor.TERMS_REGISTERED : ReceivableAuditor.TERMS_CORRECTED, "RECEIVABLE_TERMS", saved.id(),
                c.accountId(), user,
                ReceivableAuditor.map("receivableId", rec.id(), "versionNumber", saved.versionNumber(), "logicalPosition", saved.logicalPosition(),
                        "scope", saved.scope(), "replacedVersionId", replaced == null ? null : replaced.id()),
                replaced == null ? null : ReceivableAuditor.map("scheduleKind", replaced.scheduleKind(), "interestPolicy", replaced.interestPolicy()),
                ReceivableAuditor.map("scheduleKind", saved.scheduleKind(), "interestPolicy", saved.interestPolicy()));
        idempotency.complete(claim, ResourceType.RECEIVABLE_TERMS, saved.id());
        return new TermsResult(ReceivableViews.terms(saved), replaced == null ? null
                : ReceivableViews.terms(terms.find(c.accountId(), c.receivableId(), replaced.id()).orElseThrow()), false);
    }

    @Override
    @Transactional
    public TermsResult voidVersion(VoidTerms c) {
        CurrentUser user = access.writer(c.accountId());
        String reason = MovementRules.requiredReason(c.reason());
        String hash = CanonicalRequest.of("VOID_TERMS").put("accountId", c.accountId()).put("receivableId", c.receivableId())
                .put("versionId", c.versionId()).put("reason", reason).sha256();
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.VOID_TERMS, c.idempotencyKey(), hash, user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), c.receivableId(), claim);
        }
        ReceivableRecord rec = receivables.lockForUpdate(c.accountId(), c.receivableId()).orElseThrow(NOT_FOUND);
        if (rec.isCancelled()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CANCELLED", "The receivable is cancelled.");
        }
        TermsRecord version = terms.find(c.accountId(), c.receivableId(), c.versionId()).orElseThrow(TERMS_NOT_FOUND);
        if (!version.isActive()) {
            throw new ConflictException("TERMS_ALREADY_VOIDED", "The version is already voided.");
        }
        terms.voidVersion(c.accountId(), version.id(), reason, user.userId());
        auditor.record(ReceivableAuditor.TERMS_VOIDED, "RECEIVABLE_TERMS", version.id(), c.accountId(), user,
                ReceivableAuditor.map("receivableId", rec.id(), "versionNumber", version.versionNumber(), "reason", reason),
                ReceivableAuditor.map("status", version.status()), ReceivableAuditor.map("status", com.easyfinance.receivables.domain.TermsStatus.VOIDED));
        idempotency.complete(claim, ResourceType.RECEIVABLE_TERMS, version.id());
        return new TermsResult(null, ReceivableViews.terms(terms.find(c.accountId(), c.receivableId(), version.id()).orElseThrow()), false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TermsView> list(Long accountId, Long receivableId) {
        access.reader(accountId);
        receivables.find(accountId, receivableId).orElseThrow(NOT_FOUND);
        return terms.findAll(accountId, receivableId).stream().sorted(Comparator.comparingInt(TermsRecord::versionNumber)).map(ReceivableViews::terms).toList();
    }

    private TermsResult replay(Long accountId, Long receivableId, Claim claim) {
        TermsRecord t = terms.find(accountId, receivableId, claim.resourceId()).orElseThrow(TERMS_NOT_FOUND);
        TermsView replaced = t.replacesVersionId() == null ? null
                : terms.find(accountId, receivableId, t.replacesVersionId()).map(ReceivableViews::terms).orElse(null);
        return t.isActive() || t.replacesVersionId() != null || t.voidedAt() == null
                ? new TermsResult(ReceivableViews.terms(t), replaced, true)
                : new TermsResult(ReceivableViews.terms(t), null, true);
    }

    private static final java.util.function.Supplier<NotFoundException> NOT_FOUND = () -> new NotFoundException("RECEIVABLE_NOT_FOUND", "Receivable was not found.");
    private static final java.util.function.Supplier<NotFoundException> TERMS_NOT_FOUND = () -> new NotFoundException("RECEIVABLE_TERMS_NOT_FOUND", "Terms version was not found.");
}
