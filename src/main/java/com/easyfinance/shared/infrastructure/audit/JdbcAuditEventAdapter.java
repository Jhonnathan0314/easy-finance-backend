package com.easyfinance.shared.infrastructure.audit;

import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.infrastructure.observability.CorrelationIdFilter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/** Writes functional audit events to {@code audit_events} inside the caller's transaction (MANDATORY). */
@Component
public class JdbcAuditEventAdapter implements AuditEventPort {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final JdbcTemplate jdbcTemplate;

    public JdbcAuditEventAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event) {
        jdbcTemplate.update(
                """
                INSERT INTO audit_events (event_type, aggregate_type, aggregate_id, account_id, actor_user_id, actor_participant_id,
                                          occurred_at, correlation_id, metadata_json, previous_state_json, new_state_json)
                VALUES (?, ?, ?, ?, ?, ?, NOW(), ?, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb))
                """,
                event.eventType(),
                event.aggregateType(),
                event.aggregateId(),
                event.accountId(),
                event.actorUserId(),
                event.actorParticipantId(),
                MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY),
                toJson(AuditPayloadSanitizer.sanitize(event.metadata())),
                toJson(AuditPayloadSanitizer.sanitize(event.previousState())),
                toJson(AuditPayloadSanitizer.sanitize(event.newState()))
        );
    }

    private static String toJson(Map<String, Object> value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Audit event payload could not be serialized.", ex);
        }
    }
}
