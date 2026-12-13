package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.IdempotencyClaim;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.IdempotencyPort;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import com.easyfinance.shared.application.IdempotencyOutcomeContext;

/**
 * Transactional idempotency of the receivables module. The claim is inserted by the operation itself, inside its own transaction, with
 * INSERT ... ON CONFLICT DO NOTHING on (account, operation, key). Authorization is checked by the caller BEFORE claiming, so a replay is
 * authorized exactly like the original request. Nothing here depends on the existence of the target entity.
 */
@Component
public class IdempotencyService {

    public record Claim(Long id, boolean replay, ResourceType resourceType, Long resourceId) {
    }

    private final IdempotencyPort port;

    public IdempotencyService(IdempotencyPort port) {
        this.port = port;
    }

    public static String normalizeKey(String key) {
        String trimmed = key == null ? null : key.trim();
        if (trimmed == null || trimmed.length() < 8 || trimmed.length() > 100) {
            throw new BusinessRuleViolationException("IDEMPOTENCY_KEY_REQUIRED", "An idempotency key of 8 to 100 characters is required.");
        }
        return trimmed;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Claim claim(Long accountId, IdempotentOperation operation, String rawKey, String requestHash, Long userId) {
        String key = normalizeKey(rawKey);
        var inserted = port.tryInsert(accountId, operation, key, requestHash, userId);
        if (inserted.isPresent()) {
            IdempotencyOutcomeContext.set(false);
            return new Claim(inserted.get(), false, null, null);
        }
        IdempotencyClaim existing = port.find(accountId, operation, key)
                .orElseThrow(() -> new IllegalStateException("Idempotency key vanished after a conflicting insert."));
        if (!existing.requestHash().equals(requestHash)) {
            throw new ConflictException("IDEMPOTENCY_KEY_CONFLICT", "The idempotency key was already used with a different request.");
        }
        if (existing.resourceId() == null || existing.resourceType() == null) {
            throw new IllegalStateException("A committed idempotency claim has no resource.");
        }
        IdempotencyOutcomeContext.set(true);
        return new Claim(existing.id(), true, existing.resourceType(), existing.resourceId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Claim claim, ResourceType type, Long resourceId) {
        port.complete(claim.id(), type, resourceId);
    }
}
