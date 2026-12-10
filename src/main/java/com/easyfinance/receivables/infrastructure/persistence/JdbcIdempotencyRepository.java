package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.IdempotencyClaim;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.IdempotencyPort;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public class JdbcIdempotencyRepository implements IdempotencyPort {

    private final JdbcTemplate jdbc;

    public JdbcIdempotencyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * {@code ON CONFLICT DO NOTHING}: when another transaction is inserting the same key, this statement waits until that transaction
     * commits (then it inserts nothing) or aborts (then it inserts). The claim lives and dies with the operation's own transaction.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> tryInsert(Long accountId, IdempotentOperation operation, String key, String requestHash, Long userId) {
        return jdbc.query("""
                INSERT INTO receivable_idempotency_keys (account_id, operation, idempotency_key, request_hash, created_by)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (account_id, operation, idempotency_key) DO NOTHING RETURNING id
                """, (rs, n) -> rs.getLong(1), accountId, operation.name(), key, requestHash, userId).stream().findFirst();
    }

    @Override
    public Optional<IdempotencyClaim> find(Long accountId, IdempotentOperation operation, String key) {
        return jdbc.query("SELECT id, request_hash, resource_type, resource_id FROM receivable_idempotency_keys WHERE account_id = ? AND operation = ? AND idempotency_key = ?",
                (rs, n) -> new IdempotencyClaim(rs.getLong("id"), true, rs.getString("request_hash"),
                        JdbcRows.enumOrNull(ResourceType.class, rs.getString("resource_type")), JdbcRows.nullableLong(rs, "resource_id")),
                accountId, operation.name(), key).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Long claimId, ResourceType type, Long resourceId) {
        int rows = jdbc.update("UPDATE receivable_idempotency_keys SET resource_type = ?, resource_id = ? WHERE id = ?", type.name(), resourceId, claimId);
        if (rows != 1) {
            throw new IllegalStateException("Idempotency claim " + claimId + " was not found.");
        }
    }
}
