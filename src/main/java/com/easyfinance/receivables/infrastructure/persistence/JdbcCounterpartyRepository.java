package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.CounterpartyRepositoryPort;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public class JdbcCounterpartyRepository implements CounterpartyRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcCounterpartyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public CounterpartyRecord insert(CounterpartyRecord c, Long userId) {
        Long id = jdbc.queryForObject("""
                INSERT INTO counterparties (account_id, name, normalized_name, relationship, notes, status, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, c.accountId(), c.name(), c.normalizedName(), c.relationship() == null ? null : c.relationship().name(), c.notes(),
                c.status().name(), userId, userId);
        return find(c.accountId(), id).orElseThrow();
    }

    @Override
    public Optional<CounterpartyRecord> find(Long accountId, Long id) {
        return one("SELECT * FROM counterparties WHERE account_id = ? AND id = ?", accountId, id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CounterpartyRecord> lockForUpdate(Long accountId, Long id) {
        return one("SELECT * FROM counterparties WHERE account_id = ? AND id = ? FOR UPDATE", accountId, id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CounterpartyRecord> lockForShare(Long accountId, Long id) {
        return one("SELECT * FROM counterparties WHERE account_id = ? AND id = ? FOR SHARE", accountId, id);
    }

    @Override
    public List<CounterpartyRecord> list(Long accountId, CounterpartyStatus status) {
        return status == null
                ? jdbc.query("SELECT * FROM counterparties WHERE account_id = ? ORDER BY normalized_name, id", JdbcRows.COUNTERPARTY, accountId)
                : jdbc.query("SELECT * FROM counterparties WHERE account_id = ? AND status = ? ORDER BY normalized_name, id", JdbcRows.COUNTERPARTY, accountId, status.name());
    }

    @Override
    public boolean existsActiveName(Long accountId, String normalizedName, Long excludeId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM counterparties WHERE account_id = ? AND normalized_name = ? AND status = 'ACTIVE' AND (?::bigint IS NULL OR id <> ?)",
                Integer.class, accountId, normalizedName, excludeId, excludeId);
        return count != null && count > 0;
    }

    @Override
    public long countActiveReceivables(Long accountId, Long counterpartyId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM receivables WHERE account_id = ? AND counterparty_id = ? AND state = 'ACTIVE'", Long.class, accountId, counterpartyId);
        return count == null ? 0 : count;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void update(CounterpartyRecord c, Long userId) {
        jdbc.update("""
                UPDATE counterparties SET name = ?, normalized_name = ?, relationship = ?, notes = ?, status = ?, updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ?
                """, c.name(), c.normalizedName(), c.relationship() == null ? null : c.relationship().name(), c.notes(), c.status().name(), userId,
                c.accountId(), c.id());
    }

    private Optional<CounterpartyRecord> one(String sql, Object... args) {
        return jdbc.query(sql, JdbcRows.COUNTERPARTY, args).stream().findFirst();
    }
}
