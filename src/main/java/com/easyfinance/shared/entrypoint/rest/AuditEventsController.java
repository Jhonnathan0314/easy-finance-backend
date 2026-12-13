package com.easyfinance.shared.entrypoint.rest;

import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.application.audit.AuditEventQueryUseCase;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/audit-events")
public class AuditEventsController {
    private final AuditEventQueryUseCase query;
    public AuditEventsController(AuditEventQueryUseCase query) { this.query = query; }
    @GetMapping
    public AuditEventQueryUseCase.Page list(@PathVariable Long accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) String eventType, @RequestParam(required = false) String aggregateType,
            @RequestParam(required = false) Long aggregateId, @RequestParam(required = false) Long actorUserId,
            @RequestParam(required = false) String correlationId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return query.list(accountId, from, to, eventType, aggregateType, aggregateId, actorUserId, correlationId, PageQuery.of(page, size));
    }
}
