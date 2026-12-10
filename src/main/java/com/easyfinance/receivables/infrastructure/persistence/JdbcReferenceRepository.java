package com.easyfinance.receivables.infrastructure.persistence;

import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReferencePort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcReferenceRepository implements ReferencePort {

    private final JdbcTemplate jdbc;

    public JdbcReferenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean participantActiveInAccount(Long accountId, Long participantId) {
        return exists("SELECT COUNT(*) FROM account_participants WHERE account_id = ? AND participant_id = ? AND status = 'ACTIVE'", accountId, participantId);
    }

    @Override
    public boolean paymentMethodActiveInAccount(Long accountId, Long paymentMethodId) {
        return exists("SELECT COUNT(*) FROM payment_methods WHERE account_id = ? AND id = ? AND status = 'ACTIVE'", accountId, paymentMethodId);
    }

    @Override
    public boolean expenseExistsInAccount(Long accountId, Long expenseId) {
        return exists("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND id = ?", accountId, expenseId);
    }

    @Override
    public boolean incomeExistsInAccount(Long accountId, Long incomeId) {
        return exists("SELECT COUNT(*) FROM incomes WHERE account_id = ? AND id = ?", accountId, incomeId);
    }

    private boolean exists(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count != null && count > 0;
    }
}
