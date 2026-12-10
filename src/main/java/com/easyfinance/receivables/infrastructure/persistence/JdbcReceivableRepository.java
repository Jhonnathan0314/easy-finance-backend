package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableFilter;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReceivableRepositoryPort;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.RowPage;
import com.easyfinance.receivables.domain.LedgerMath;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ReceivableState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class JdbcReceivableRepository implements ReceivableRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcReceivableRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ReceivableRecord insert(ReceivableRecord r, Long userId) {
        Long id = jdbc.queryForObject("""
                INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, description, notes, state,
                    reported_original_principal, prior_recovery_evidence, originated_on, originated_precision,
                    opening_principal, disbursed_principal_registered, recovered_principal_registered, interest_collected_registered,
                    principal_outstanding, ledger_revision, created_by, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, r.accountId(), r.counterpartyId(), r.ownerParticipantId(), r.name(), r.description(), r.notes(), r.state().name(),
                r.reportedOriginalPrincipal(), r.priorRecoveryEvidence().name(), r.originated().date(), r.originated().precision().name(),
                r.openingPrincipal(), r.disbursedPrincipalRegistered(), r.recoveredPrincipalRegistered(), r.interestCollectedRegistered(),
                r.principalOutstanding(), r.ledgerRevision(), userId, userId);
        return find(r.accountId(), id).orElseThrow();
    }

    @Override
    public Optional<ReceivableRecord> find(Long accountId, Long id) {
        return jdbc.query("SELECT * FROM receivables WHERE account_id = ? AND id = ?", JdbcRows.RECEIVABLE, accountId, id).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ReceivableRecord> lockForUpdate(Long accountId, Long id) {
        return jdbc.query("SELECT * FROM receivables WHERE account_id = ? AND id = ? FOR UPDATE", JdbcRows.RECEIVABLE, accountId, id).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void updateLedger(Long accountId, Long id, LedgerMath.Aggregates a, ReceivableState state, Long userId) {
        int rows = jdbc.update("""
                UPDATE receivables SET opening_principal = ?, disbursed_principal_registered = ?, recovered_principal_registered = ?,
                    interest_collected_registered = ?, principal_outstanding = ?, state = ?, ledger_revision = ledger_revision + 1,
                    updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ?
                """, a.opening(), a.disbursed(), a.recovered(), a.interest(), a.outstanding(), state.name(), userId, accountId, id);
        requireOne(rows);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void updateMetadata(ReceivableRecord r, Long userId) {
        int rows = jdbc.update("""
                UPDATE receivables SET name = ?, description = ?, notes = ?, reported_original_principal = ?, prior_recovery_evidence = ?,
                    updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ?
                """, r.name(), r.description(), r.notes(), r.reportedOriginalPrincipal(), r.priorRecoveryEvidence().name(), userId, r.accountId(), r.id());
        requireOne(rows);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void markCancelled(Long accountId, Long id, String reason, Long userId) {
        int rows = jdbc.update("""
                UPDATE receivables SET state = 'CANCELLED', opening_principal = 0, disbursed_principal_registered = 0, recovered_principal_registered = 0,
                    interest_collected_registered = 0, principal_outstanding = 0, ledger_revision = ledger_revision + 1,
                    cancelled_at = NOW(), cancelled_by = ?, cancel_reason = ?, updated_at = NOW(), updated_by = ?
                WHERE account_id = ? AND id = ?
                """, userId, reason, userId, accountId, id);
        requireOne(rows);
    }

    @Override
    public RowPage<ReceivableRecord> list(ReceivableFilter f) {
        StringBuilder where = new StringBuilder(" WHERE r.account_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(f.accountId());
        if (f.state() != null) {
            where.append(" AND r.state = ?");
            args.add(f.state().name());
        }
        if (f.counterpartyId() != null) {
            where.append(" AND r.counterparty_id = ?");
            args.add(f.counterpartyId());
        }
        String column = switch (f.sort() == null ? "created" : f.sort()) {
            case "name" -> "lower(r.name)";
            case "outstanding" -> "r.principal_outstanding";
            default -> "r.id";
        };
        String direction = f.descending() ? "DESC" : "ASC";
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM receivables r" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(f.size());
        pageArgs.add((long) f.page() * f.size());
        List<ReceivableRecord> items = jdbc.query("SELECT r.* FROM receivables r" + where + " ORDER BY " + column + " " + direction + ", r.id " + direction
                + " LIMIT ? OFFSET ?", JdbcRows.RECEIVABLE, pageArgs.toArray());
        return new RowPage<>(items, total == null ? 0 : total);
    }

    @Override
    public String counterpartyName(Long accountId, Long counterpartyId) {
        return jdbc.queryForObject("SELECT name FROM counterparties WHERE account_id = ? AND id = ?", String.class, accountId, counterpartyId);
    }

    @Override
    public Map<Long, String> counterpartyNames(Long accountId, Collection<Long> ids) {
        Map<Long, String> names = new HashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(accountId);
        args.addAll(ids);
        jdbc.query("SELECT id, name FROM counterparties WHERE account_id = ? AND id IN (" + placeholders + ")",
                rs -> { names.put(rs.getLong("id"), rs.getString("name")); }, args.toArray());
        return names;
    }

    private static void requireOne(int rows) {
        if (rows != 1) {
            throw new IllegalStateException("Expected to update exactly one receivable row but updated " + rows);
        }
    }
}
