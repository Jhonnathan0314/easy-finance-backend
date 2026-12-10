package com.easyfinance.receivables.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** One row of the single ledger. */
public record MovementRecord(
        Long id, Long accountId, Long receivableId, MovementType type, BigDecimal capitalAmount, BigDecimal interestAmount, PartialDate when,
        CashEffect cashEffect, CashNoneReason cashNoneReason, CashReference reference, Long paymentMethodId, Long participantId, MovementStatus status,
        CancelKind cancelKind, Instant cancelledAt, String cancelReason, Long replacesMovementId, String notes, Instant createdAt
) {
    public LedgerMath.Entry toEntry() {
        return new LedgerMath.Entry(id, type, capitalAmount, interestAmount, when);
    }

    public boolean isActive() {
        return status == MovementStatus.ACTIVE;
    }
}
