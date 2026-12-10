package com.easyfinance.receivables.application.usecase;

import com.easyfinance.receivables.application.command.ReceivableCommands.ChangeCounterpartyStatus;
import com.easyfinance.receivables.application.command.ReceivableCommands.CreateCounterparty;
import com.easyfinance.receivables.application.command.ReceivableCommands.UpdateCounterparty;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.CounterpartiesPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.CounterpartyRepositoryPort;
import com.easyfinance.receivables.application.response.ReceivableResponses.CounterpartyResult;
import com.easyfinance.receivables.application.response.ReceivableResponses.CounterpartyView;
import com.easyfinance.receivables.application.service.CanonicalRequest;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.application.service.IdempotencyService.Claim;
import com.easyfinance.receivables.application.service.ReceivableAccess;
import com.easyfinance.receivables.application.service.ReceivableAuditor;
import com.easyfinance.receivables.application.service.ReceivableViews;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.CounterpartyRelationship;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Counterparties (third parties). Lock order of the module, always in this order and never reversed:
 * idempotency claim -> counterparty row -> receivable row. Creating a receivable takes the counterparty row FOR SHARE and deactivating it
 * takes FOR UPDATE, so a counterparty can never be deactivated concurrently with the creation of an active receivable.
 */
@Service
public class CounterpartyUseCase implements CounterpartiesPort {

    private final ReceivableAccess access;
    private final CounterpartyRepositoryPort counterparties;
    private final IdempotencyService idempotency;
    private final ReceivableAuditor auditor;

    public CounterpartyUseCase(ReceivableAccess access, CounterpartyRepositoryPort counterparties, IdempotencyService idempotency, ReceivableAuditor auditor) {
        this.access = access;
        this.counterparties = counterparties;
        this.idempotency = idempotency;
        this.auditor = auditor;
    }

    @Override
    @Transactional
    public CounterpartyResult create(CreateCounterparty c) {
        CurrentUser user = access.writer(c.accountId());
        String name = name(c.name());
        String notes = notes(c.notes());
        String hash = CanonicalRequest.of("CREATE_COUNTERPARTY").put("accountId", c.accountId()).put("name", name)
                .put("relationship", c.relationship()).put("notes", notes).sha256();
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.CREATE_COUNTERPARTY, c.idempotencyKey(), hash, user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), claim);
        }
        String normalized = normalize(name);
        if (counterparties.existsActiveName(c.accountId(), normalized, null)) {
            throw nameExists();
        }
        CounterpartyRecord saved;
        try {
            saved = counterparties.insert(new CounterpartyRecord(null, c.accountId(), name, normalized, c.relationship(), notes,
                    CounterpartyStatus.ACTIVE, null, null), user.userId());
        } catch (DuplicateKeyException ex) {
            throw nameExists();
        }
        auditor.record(ReceivableAuditor.COUNTERPARTY_CREATED, "COUNTERPARTY", saved.id(), c.accountId(), user,
                ReceivableAuditor.map("counterpartyId", saved.id()), null, snapshot(saved));
        idempotency.complete(claim, ResourceType.COUNTERPARTY, saved.id());
        return new CounterpartyResult(ReceivableViews.counterparty(saved), false);
    }

    /**
     * PATCH is NOT assumed idempotent by its HTTP method: the row is locked, only the provided fields are compared with the stored ones and,
     * when nothing effectively changes, no write and no audit event happen. Concurrent PATCHes serialize on the row lock.
     */
    @Override
    @Transactional
    public CounterpartyView update(UpdateCounterparty u) {
        CurrentUser user = access.writer(u.accountId());
        CounterpartyRecord current = counterparties.lockForUpdate(u.accountId(), u.counterpartyId()).orElseThrow(NOT_FOUND);
        String name = u.name() == null ? current.name() : name(u.name());
        String notes = u.notes() == null ? current.notes() : notes(u.notes());
        CounterpartyRelationship relationship = u.relationship() == null ? current.relationship() : u.relationship();
        if (name.equals(current.name()) && Objects.equals(notes, current.notes()) && Objects.equals(relationship, current.relationship())) {
            return ReceivableViews.counterparty(current);
        }
        String normalized = normalize(name);
        if (current.status() == CounterpartyStatus.ACTIVE && !normalized.equals(current.normalizedName())
                && counterparties.existsActiveName(u.accountId(), normalized, current.id())) {
            throw nameExists();
        }
        CounterpartyRecord updated = current.withEditable(name, normalized, relationship, notes);
        try {
            counterparties.update(updated, user.userId());
        } catch (DuplicateKeyException ex) {
            throw nameExists();
        }
        auditor.record(ReceivableAuditor.COUNTERPARTY_UPDATED, "COUNTERPARTY", current.id(), u.accountId(), user,
                ReceivableAuditor.map("counterpartyId", current.id()), snapshot(current), snapshot(updated));
        return ReceivableViews.counterparty(counterparties.find(u.accountId(), u.counterpartyId()).orElseThrow());
    }

    @Override
    @Transactional
    public CounterpartyResult deactivate(ChangeCounterpartyStatus c) {
        CurrentUser user = access.writer(c.accountId());
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.DEACTIVATE_COUNTERPARTY, c.idempotencyKey(),
                statusHash("DEACTIVATE_COUNTERPARTY", c), user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), claim);
        }
        CounterpartyRecord current = counterparties.lockForUpdate(c.accountId(), c.counterpartyId()).orElseThrow(NOT_FOUND);
        if (current.status() == CounterpartyStatus.INACTIVE) {
            throw new ConflictException("COUNTERPARTY_ALREADY_INACTIVE", "The counterparty is already inactive.");
        }
        if (counterparties.countActiveReceivables(c.accountId(), c.counterpartyId()) > 0) {
            throw new BusinessRuleViolationException("COUNTERPARTY_HAS_ACTIVE_RECEIVABLES", "The counterparty still has active receivables.");
        }
        counterparties.update(current.withStatus(CounterpartyStatus.INACTIVE), user.userId());
        auditor.record(ReceivableAuditor.COUNTERPARTY_DEACTIVATED, "COUNTERPARTY", current.id(), c.accountId(), user,
                ReceivableAuditor.map("counterpartyId", current.id()), ReceivableAuditor.map("status", CounterpartyStatus.ACTIVE),
                ReceivableAuditor.map("status", CounterpartyStatus.INACTIVE));
        idempotency.complete(claim, ResourceType.COUNTERPARTY, current.id());
        return new CounterpartyResult(ReceivableViews.counterparty(counterparties.find(c.accountId(), c.counterpartyId()).orElseThrow()), false);
    }

    @Override
    @Transactional
    public CounterpartyResult reactivate(ChangeCounterpartyStatus c) {
        CurrentUser user = access.writer(c.accountId());
        Claim claim = idempotency.claim(c.accountId(), IdempotentOperation.REACTIVATE_COUNTERPARTY, c.idempotencyKey(),
                statusHash("REACTIVATE_COUNTERPARTY", c), user.userId());
        if (claim.replay()) {
            return replay(c.accountId(), claim);
        }
        CounterpartyRecord current = counterparties.lockForUpdate(c.accountId(), c.counterpartyId()).orElseThrow(NOT_FOUND);
        if (current.status() == CounterpartyStatus.ACTIVE) {
            throw new ConflictException("COUNTERPARTY_ALREADY_ACTIVE", "The counterparty is already active.");
        }
        if (counterparties.existsActiveName(c.accountId(), current.normalizedName(), current.id())) {
            throw nameExists();
        }
        try {
            counterparties.update(current.withStatus(CounterpartyStatus.ACTIVE), user.userId());
        } catch (DuplicateKeyException ex) {
            throw nameExists();
        }
        auditor.record(ReceivableAuditor.COUNTERPARTY_REACTIVATED, "COUNTERPARTY", current.id(), c.accountId(), user,
                ReceivableAuditor.map("counterpartyId", current.id()), ReceivableAuditor.map("status", CounterpartyStatus.INACTIVE),
                ReceivableAuditor.map("status", CounterpartyStatus.ACTIVE));
        idempotency.complete(claim, ResourceType.COUNTERPARTY, current.id());
        return new CounterpartyResult(ReceivableViews.counterparty(counterparties.find(c.accountId(), c.counterpartyId()).orElseThrow()), false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CounterpartyView> list(Long accountId, CounterpartyStatus status) {
        access.reader(accountId);
        return counterparties.list(accountId, status).stream().map(ReceivableViews::counterparty).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CounterpartyView get(Long accountId, Long counterpartyId) {
        access.reader(accountId);
        return ReceivableViews.counterparty(counterparties.find(accountId, counterpartyId).orElseThrow(NOT_FOUND));
    }

    private CounterpartyResult replay(Long accountId, Claim claim) {
        return new CounterpartyResult(ReceivableViews.counterparty(counterparties.find(accountId, claim.resourceId()).orElseThrow()), true);
    }

    private static String statusHash(String operation, ChangeCounterpartyStatus c) {
        return CanonicalRequest.of(operation).put("accountId", c.accountId()).put("counterpartyId", c.counterpartyId()).sha256();
    }

    private static java.util.function.Supplier<NotFoundException> NOT_FOUND = () -> new NotFoundException("COUNTERPARTY_NOT_FOUND", "Counterparty was not found.");

    private static ConflictException nameExists() {
        return new ConflictException("COUNTERPARTY_NAME_EXISTS", "An active counterparty with this name already exists.");
    }

    static String name(String value) {
        String name = CanonicalRequest.text(value);
        if (name == null || name.length() > 150) {
            throw new BusinessRuleViolationException("COUNTERPARTY_NAME_INVALID", "The counterparty name is required (at most 150 characters).");
        }
        return name;
    }

    private static String notes(String value) {
        String notes = CanonicalRequest.text(value);
        if (notes != null && notes.length() > 1000) {
            throw new BusinessRuleViolationException("NOTES_TOO_LONG", "Notes accept at most 1000 characters.");
        }
        return notes;
    }

    static String normalize(String name) {
        return name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static java.util.Map<String, Object> snapshot(CounterpartyRecord c) {
        return ReceivableAuditor.map("name", c.name(), "relationship", c.relationship(), "notes", c.notes(), "status", c.status());
    }
}
