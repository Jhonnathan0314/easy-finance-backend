package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.TermsRepositoryPort;
import com.easyfinance.receivables.domain.TermsRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public class JdbcTermsRepository implements TermsRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcTermsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TermsRecord insert(TermsRecord t, Long userId) {
        Long id = jdbc.queryForObject("""
                INSERT INTO receivable_terms (account_id, receivable_id, version_number, logical_position, scope, schedule_kind, agreed_installment_count,
                    installment_amount, periodicity, interest_policy, stated_periodic_rate, rate_period, effective_on, effective_precision,
                    reason, notes, replaces_version_id, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, t.accountId(), t.receivableId(), t.versionNumber(), t.logicalPosition(), t.scope().name(), t.scheduleKind().name(),
                t.agreedInstallmentCount(), t.installmentAmount(), t.periodicity() == null ? null : t.periodicity().name(), t.interestPolicy().name(),
                t.statedPeriodicRate(), t.statedPeriodicRate() == null ? null : "MONTHLY", t.effective().date(), t.effective().precision().name(),
                t.reason(), t.notes(), t.replacesVersionId(), userId, userId);
        return find(t.accountId(), t.receivableId(), id).orElseThrow();
    }

    @Override
    public Optional<TermsRecord> find(Long accountId, Long receivableId, Long id) {
        return jdbc.query("SELECT * FROM receivable_terms WHERE account_id = ? AND receivable_id = ? AND id = ?", JdbcRows.TERMS, accountId, receivableId, id)
                .stream().findFirst();
    }

    @Override
    public List<TermsRecord> findAll(Long accountId, Long receivableId) {
        return jdbc.query("SELECT * FROM receivable_terms WHERE account_id = ? AND receivable_id = ? ORDER BY version_number", JdbcRows.TERMS, accountId, receivableId);
    }

    @Override
    public int maxVersionNumber(Long receivableId) {
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(version_number), 0) FROM receivable_terms WHERE receivable_id = ?", Integer.class, receivableId);
        return max == null ? 0 : max;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void voidVersion(Long accountId, Long id, String reason, Long userId) {
        int rows = jdbc.update("""
                UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = ?, updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ? AND status = 'ACTIVE'
                """, userId, reason, userId, accountId, id);
        if (rows != 1) {
            throw new IllegalStateException("Expected to void exactly one ACTIVE terms version but updated " + rows);
        }
    }
}
