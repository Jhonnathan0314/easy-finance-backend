package com.easyfinance.receivables.application.service;

import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** One functional audit event per domain write, in the operation's own transaction (the adapter requires an active one). */
@Component
public class ReceivableAuditor {

    public static final String COUNTERPARTY_CREATED = "COUNTERPARTY_CREATED";
    public static final String COUNTERPARTY_UPDATED = "COUNTERPARTY_UPDATED";
    public static final String COUNTERPARTY_DEACTIVATED = "COUNTERPARTY_DEACTIVATED";
    public static final String COUNTERPARTY_REACTIVATED = "COUNTERPARTY_REACTIVATED";
    public static final String RECEIVABLE_CREATED = "RECEIVABLE_CREATED";
    public static final String RECEIVABLE_UPDATED = "RECEIVABLE_UPDATED";
    public static final String RECEIVABLE_CANCELLED = "RECEIVABLE_CANCELLED";
    public static final String MOVEMENT_REGISTERED = "RECEIVABLE_MOVEMENT_REGISTERED";
    public static final String MOVEMENT_CANCELLED = "RECEIVABLE_MOVEMENT_CANCELLED";
    public static final String MOVEMENT_REPLACED = "RECEIVABLE_MOVEMENT_REPLACED";
    public static final String TERMS_REGISTERED = "RECEIVABLE_TERMS_REGISTERED";
    public static final String TERMS_VOIDED = "RECEIVABLE_TERMS_VOIDED";
    public static final String TERMS_CORRECTED = "RECEIVABLE_TERMS_CORRECTED";

    private final AuditEventPort port;

    public ReceivableAuditor(AuditEventPort port) {
        this.port = port;
    }

    public void record(String type, String aggregateType, Long aggregateId, Long accountId, CurrentUser user,
                       Map<String, Object> metadata, Map<String, Object> before, Map<String, Object> after) {
        port.record(new AuditEvent(type, aggregateType, aggregateId, accountId, user.userId(), user.participantId(), metadata, before, after));
    }

    public static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            map.put((String) keyValues[i], value instanceof java.math.BigDecimal b ? b.toPlainString() : value == null ? null : value instanceof Enum<?> e ? e.name() : value);
        }
        return map;
    }
}
