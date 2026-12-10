package com.easyfinance.receivables.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** One version of the informational terms of a receivable. Economic content is immutable (also enforced by a trigger). */
public record TermsRecord(
        Long id, Long accountId, Long receivableId, int versionNumber, int logicalPosition, TermsScope scope, ScheduleKind scheduleKind,
        Integer agreedInstallmentCount, BigDecimal installmentAmount, Periodicity periodicity, InterestPolicy interestPolicy,
        BigDecimal statedPeriodicRate, PartialDate effective, String reason, String notes, TermsStatus status,
        Instant voidedAt, String voidReason, Long replacesVersionId, Instant createdAt
) {
    public boolean isActive() {
        return status == TermsStatus.ACTIVE;
    }
}
