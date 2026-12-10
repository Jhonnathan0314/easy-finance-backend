package com.easyfinance.shared.application.audit;

import java.util.Map;

/**
 * Functional audit event written to {@code audit_events}. Metadata and state snapshots must only hold
 * non-sensitive business data (never credentials, tokens or headers). Actor and correlation id are resolved by the
 * adapter/use case, not by the caller's request payload.
 */
public record AuditEvent(
        String eventType,
        String aggregateType,
        Long aggregateId,
        Long accountId,
        Long actorUserId,
        Long actorParticipantId,
        Map<String, Object> metadata,
        Map<String, Object> previousState,
        Map<String, Object> newState
) {
}
