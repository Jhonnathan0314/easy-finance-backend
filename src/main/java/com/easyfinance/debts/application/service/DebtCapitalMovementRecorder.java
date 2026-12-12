package com.easyfinance.debts.application.service;

import com.easyfinance.debts.application.port.out.DebtCapitalMovementRepositoryPort;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.domain.model.DebtCapitalMovement;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** Persists a capital movement and writes its functional audit event. Joins the caller's transaction. */
@Component
public class DebtCapitalMovementRecorder {

    public static final String REGISTERED = "DEBT_CAPITAL_MOVEMENT_REGISTERED";
    public static final String CANCELLED = "DEBT_CAPITAL_MOVEMENT_CANCELLED";
    private static final String AGGREGATE = "DEBT_CAPITAL_MOVEMENT";

    private final DebtCapitalMovementRepositoryPort repository;
    private final AuditEventPort auditEventPort;

    public DebtCapitalMovementRecorder(DebtCapitalMovementRepositoryPort repository, AuditEventPort auditEventPort) {
        this.repository = repository;
        this.auditEventPort = auditEventPort;
    }

    public DebtCapitalMovement register(CurrentUser user, DebtCapitalMovement movement, BigDecimal totalBefore, BigDecimal totalAfter) {
        DebtCapitalMovement saved = repository.save(movement);
        audit(REGISTERED, user, saved, totalBefore, totalAfter);
        return saved;
    }

    public DebtCapitalMovement cancel(CurrentUser user, DebtCapitalMovement cancelled, BigDecimal totalBefore, BigDecimal totalAfter) {
        DebtCapitalMovement saved = repository.save(cancelled);
        audit(CANCELLED, user, saved, totalBefore, totalAfter);
        return saved;
    }

    public static DebtCapitalMovementResponse toResponse(DebtCapitalMovement m) {
        return new DebtCapitalMovementResponse(
                m.id(), m.debtId(), m.movementType().name(), m.amount().amount(), m.amount().currency().name(),
                m.movementDate(), m.datePrecision().name(), m.cashEffect().name(), m.status().name(), m.notes(), m.createdAt(), m.idempotencyKey(),
                m.cash().paymentMethodId(), m.cash().participantId(), m.cash().noneReason() == null ? null : m.cash().noneReason().name(), m.cash().incomeReferenceId()
        );
    }

    private void audit(String type, CurrentUser user, DebtCapitalMovement m, BigDecimal totalBefore, BigDecimal totalAfter) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("debtId", m.debtId());
        metadata.put("movementId", m.id());
        metadata.put("movementType", m.movementType().name());
        metadata.put("amount", m.amount().amount().toPlainString());
        metadata.put("datePrecision", m.datePrecision().name());
        metadata.put("cashEffect", m.cashEffect().name());
        if (m.movementDate() != null) {
            metadata.put("movementDate", m.movementDate().toString());
        }
        if (m.cash().paymentMethodId() != null) {
            metadata.put("paymentMethodId", m.cash().paymentMethodId());
            metadata.put("participantId", m.cash().participantId());
        }
        if (m.cash().noneReason() != null) {
            metadata.put("cashNoneReason", m.cash().noneReason().name());
            metadata.put("cashReferenceIncomeId", m.cash().incomeReferenceId());
        }
        auditEventPort.record(new AuditEvent(
                type, AGGREGATE, m.id(), m.accountId(), user.userId(), user.participantId(), metadata,
                Map.of("totalAmount", totalBefore.toPlainString()),
                Map.of("totalAmount", totalAfter.toPlainString(), "status", m.status().name())
        ));
    }
}
