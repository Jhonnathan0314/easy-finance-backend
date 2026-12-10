package com.easyfinance.receivables.domain;

import java.time.Instant;

/** Persistent state of a counterparty (third party of the account; never a participant). */
public record CounterpartyRecord(
        Long id, Long accountId, String name, String normalizedName, CounterpartyRelationship relationship, String notes,
        CounterpartyStatus status, Instant createdAt, Instant updatedAt
) {
    public CounterpartyRecord withEditable(String name, String normalizedName, CounterpartyRelationship relationship, String notes) {
        return new CounterpartyRecord(id, accountId, name, normalizedName, relationship, notes, status, createdAt, updatedAt);
    }

    public CounterpartyRecord withStatus(CounterpartyStatus newStatus) {
        return new CounterpartyRecord(id, accountId, name, normalizedName, relationship, notes, newStatus, createdAt, updatedAt);
    }
}
