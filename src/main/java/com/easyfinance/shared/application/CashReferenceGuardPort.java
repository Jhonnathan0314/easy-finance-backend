package com.easyfinance.shared.application;

import java.math.BigDecimal;

/**
 * EF-09 integrity: an income / expense that movements point to (ALREADY_RECORDED_ELSEWHERE, kind EF_INCOME / EF_EXPENSE) can be referenced by SEVERAL movements, but
 * the SUM of the ACTIVE ones must never exceed the amount of the record. Shared by debts (loans received -> income), receivables (money lent -> expense, collections -> income)
 * and by the income / expense writers (a referenced record cannot be cancelled or reduced below what is referenced).
 *
 * <p>Locking: every method locks the referenced record {@code FOR UPDATE} BEFORE reading the sums, and the sums are read with a statement that starts after the lock
 * (READ COMMITTED), so concurrent writers serialize on the record row and the second one sees the first one's committed movement. Global order of the writers that
 * use it: account row (shared, only debts) -> debt / receivable row -> referenced income / expense row. The income / expense writers take only their own row first.
 * Movements are never rewritten; cancelled movements do not count (a replacement cancels its predecessor, so the predecessor is excluded explicitly where it is still ACTIVE).
 */
public interface CashReferenceGuardPort {

    String EXCEEDS_CODE = "CASH_REFERENCE_EXCEEDS_RECORD";
    String NOT_FOUND_CODE = "CASH_REFERENCE_NOT_FOUND";
    String REFERENCED_CODE = "RECORD_REFERENCED_BY_CASH_MOVEMENTS";

    enum RecordKind {
        EXPENSE, INCOME
    }

    /**
     * New / replacing movement: locks the record and fails with 422 {@link #EXCEEDS_CODE} when (sum of the ACTIVE referencing movements, excluding
     * {@code excludeReceivableMovementId}) + {@code adding} exceeds the effective amount of the record. A record that is not ACTIVE fails with 422 {@link #NOT_FOUND_CODE}.
     */
    void requireCapacity(Long accountId, RecordKind kind, Long recordId, BigDecimal adding, Long excludeReceivableMovementId);

    /** Same check as {@link #requireCapacity} but WITHOUT locking (usable in read-only transactions: previews). The write re-validates under the lock. */
    void previewCapacity(Long accountId, RecordKind kind, Long recordId, BigDecimal adding, Long excludeReceivableMovementId);

    /**
     * Record side: call it with the record row ALREADY locked by the writer (or not: it locks it). Fails with 409 {@link #REFERENCED_CODE} when the ACTIVE movements that
     * reference the record add up to more than {@code newEffectiveAmount} (ZERO when the record is cancelled). Does nothing when nothing references the record.
     */
    void requireRecordCanChange(Long accountId, RecordKind kind, Long recordId, BigDecimal newEffectiveAmount);

    /** True when at least one ACTIVE movement references the record (used to refuse changes that alter its effective amount in ways the caller cannot size). */
    boolean isReferenced(Long accountId, RecordKind kind, Long recordId);
}
