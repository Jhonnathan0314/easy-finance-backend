package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.MovementRepositoryPort;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.MovementRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public class JdbcMovementRepository implements MovementRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcMovementRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public MovementRecord insert(MovementRecord m, Long userId) {
        Long id = jdbc.queryForObject("""
                INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision,
                    cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id, cash_reference_text, payment_method_id, participant_id, replaces_movement_id, notes, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, m.accountId(), m.receivableId(), m.type().name(), m.capitalAmount(), m.interestAmount(), m.when().date(),
                m.when().precision().name(), m.cashEffect().name(), m.cashNoneReason() == null ? null : m.cashNoneReason().name(),
                m.reference() == null ? null : m.reference().kind().name(), m.reference() == null ? null : m.reference().recordId(),
                m.reference() == null ? null : m.reference().text(), m.paymentMethodId(), m.participantId(), m.replacesMovementId(), m.notes(), userId, userId);
        return find(m.accountId(), m.receivableId(), id).orElseThrow();
    }

    @Override
    public Optional<MovementRecord> find(Long accountId, Long receivableId, Long id) {
        return jdbc.query("SELECT * FROM receivable_movements WHERE account_id = ? AND receivable_id = ? AND id = ?", JdbcRows.MOVEMENT,
                accountId, receivableId, id).stream().findFirst();
    }

    @Override
    public List<MovementRecord> findAll(Long accountId, Long receivableId) {
        return jdbc.query("SELECT * FROM receivable_movements WHERE account_id = ? AND receivable_id = ? ORDER BY id", JdbcRows.MOVEMENT, accountId, receivableId);
    }

    @Override
    public List<MovementRecord> findActive(Long accountId, Long receivableId) {
        return jdbc.query("SELECT * FROM receivable_movements WHERE account_id = ? AND receivable_id = ? AND status = 'ACTIVE' ORDER BY id", JdbcRows.MOVEMENT,
                accountId, receivableId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(Long accountId, Long id, CancelKind kind, String reason, Long userId) {
        int rows = jdbc.update("""
                UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = ?, cancel_reason = ?, cancelled_at = NOW(), cancelled_by = ?,
                    updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ? AND status = 'ACTIVE'
                """, kind.name(), reason, userId, userId, accountId, id);
        if (rows != 1) {
            throw new IllegalStateException("Expected to cancel exactly one ACTIVE movement but updated " + rows);
        }
    }
}
