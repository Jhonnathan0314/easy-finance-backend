package com.easyfinance.shared.application.audit;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class AuditEventQueryUseCase {
    public record Page(List<AuditEventView> content, int page, int size, long totalElements, int totalPages) { }
    private final JdbcTemplate jdbc;
    private final AccountAuthorizationService authorization;
    private final CurrentUserProvider users;
    private final ObjectMapper mapper;

    public AuditEventQueryUseCase(JdbcTemplate jdbc, AccountAuthorizationService authorization,
                                  CurrentUserProvider users, ObjectMapper mapper) {
        this.jdbc = jdbc; this.authorization = authorization; this.users = users; this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public Page list(Long accountId, Instant from, Instant to, String eventType, String aggregateType,
                     Long aggregateId, Long actorUserId, String correlationId, PageQuery pageQuery) {
        CurrentUser user = users.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        List<Object> args = new ArrayList<>();
        String where = " WHERE account_id = ?"; args.add(accountId);
        if (from != null) { where += " AND occurred_at >= ?"; args.add(sqlInstant(from)); }
        if (to != null) { where += " AND occurred_at < ?"; args.add(sqlInstant(to)); }
        if (eventType != null && !eventType.isBlank()) { where += " AND event_type = ?"; args.add(eventType); }
        if (aggregateType != null && !aggregateType.isBlank()) { where += " AND aggregate_type = ?"; args.add(aggregateType); }
        if (aggregateId != null) { where += " AND aggregate_id = ?"; args.add(aggregateId); }
        if (actorUserId != null) { where += " AND actor_user_id = ?"; args.add(actorUserId); }
        if (correlationId != null && !correlationId.isBlank()) { where += " AND correlation_id = ?"; args.add(correlationId); }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events" + where, Long.class, args.toArray());
        int page = pageQuery.page(); int size = pageQuery.size();
        List<Object> pageArgs = new ArrayList<>(args); pageArgs.add(size); pageArgs.add(page * size);
        List<AuditEventView> content = jdbc.query("SELECT id,event_type,aggregate_type,aggregate_id,account_id,actor_user_id,actor_participant_id,occurred_at,correlation_id,metadata_json,previous_state_json,new_state_json FROM audit_events" + where + " ORDER BY occurred_at DESC,id DESC LIMIT ? OFFSET ?", pageArgs.toArray(), (rs, n) -> new AuditEventView(
                rs.getLong("id"), rs.getString("event_type"), rs.getString("aggregate_type"), nullable(rs.getLong("aggregate_id"), rs.wasNull()),
                nullable(rs.getLong("account_id"), rs.wasNull()), nullable(rs.getLong("actor_user_id"), rs.wasNull()), nullable(rs.getLong("actor_participant_id"), rs.wasNull()),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(), rs.getString("correlation_id"),
                json(rs.getString("metadata_json")), json(rs.getString("previous_state_json")), json(rs.getString("new_state_json"))));
        return new Page(content, page, size, total, (int) Math.ceil((double) total / size));
    }
    private Map<String,Object> json(String raw) { try { return raw == null ? null : mapper.readValue(raw, new TypeReference<>() {}); } catch (Exception e) { return Map.of(); } }
    private static OffsetDateTime sqlInstant(Instant value) { return value.atOffset(ZoneOffset.UTC); }
    private static Long nullable(long value, boolean wasNull) { return wasNull ? null : value; }
}
