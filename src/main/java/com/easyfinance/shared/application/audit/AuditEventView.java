package com.easyfinance.shared.application.audit;

import java.time.Instant;
import java.util.Map;

public record AuditEventView(Long id, String eventType, String aggregateType, Long aggregateId, Long accountId,
                             Long actorUserId, Long actorParticipantId, Instant occurredAt, String correlationId,
                             Map<String, Object> metadata, Map<String, Object> previousState, Map<String, Object> newState) { }
