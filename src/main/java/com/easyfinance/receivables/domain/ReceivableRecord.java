package com.easyfinance.receivables.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Persistent state of a receivable, including its stored aggregates (guarded by the consistency guard). */
public record ReceivableRecord(
        Long id, Long accountId, Long counterpartyId, Long ownerParticipantId, String name, String description, String notes,
        ReceivableState state, BigDecimal reportedOriginalPrincipal, PriorRecoveryEvidence priorRecoveryEvidence, PartialDate originated,
        BigDecimal openingPrincipal, BigDecimal disbursedPrincipalRegistered, BigDecimal recoveredPrincipalRegistered,
        BigDecimal interestCollectedRegistered, BigDecimal principalOutstanding, long ledgerRevision,
        Instant cancelledAt, String cancelReason, Instant createdAt, Instant updatedAt
) {
    public LedgerMath.Aggregates aggregates() {
        return new LedgerMath.Aggregates(openingPrincipal, disbursedPrincipalRegistered, recoveredPrincipalRegistered,
                interestCollectedRegistered, principalOutstanding);
    }

    public ReceivableRecord withMetadata(String newName, String newDescription, String newNotes, BigDecimal newReported, PriorRecoveryEvidence newEvidence) {
        return new ReceivableRecord(id, accountId, counterpartyId, ownerParticipantId, newName, newDescription, newNotes, state, newReported,
                newEvidence, originated, openingPrincipal, disbursedPrincipalRegistered, recoveredPrincipalRegistered, interestCollectedRegistered,
                principalOutstanding, ledgerRevision, cancelledAt, cancelReason, createdAt, updatedAt);
    }

    public boolean isCancelled() {
        return state == ReceivableState.CANCELLED;
    }
}
