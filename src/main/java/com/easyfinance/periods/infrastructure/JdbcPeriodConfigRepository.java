package com.easyfinance.periods.infrastructure;

import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class JdbcPeriodConfigRepository implements PeriodConfigRepositoryPort {

    private final JdbcTemplate jdbc;

    public JdbcPeriodConfigRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<StoredConfig> findByAccount(Long accountId) {
        return jdbc.query("SELECT id, account_id, cycle_start_day, effective_year, effective_month, created_at FROM account_period_configs "
                        + "WHERE account_id = ? ORDER BY effective_year, effective_month",
                (rs, n) -> new StoredConfig(rs.getLong("id"), rs.getLong("account_id"), rs.getInt("cycle_start_day"), rs.getInt("effective_year"),
                        rs.getInt("effective_month"), rs.getTimestamp("created_at").toInstant()), accountId);
    }

    @Override
    public void lockAccount(Long accountId) {
        jdbc.query("SELECT id FROM accounts WHERE id = ? FOR UPDATE", rs -> {
        }, accountId);
    }

    @Override
    public StoredConfig insert(Long accountId, int cycleStartDay, int effectiveYear, int effectiveMonth, Long createdBy) {
        return jdbc.queryForObject("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month, created_by) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING id, account_id, cycle_start_day, effective_year, effective_month, created_at",
                (rs, n) -> new StoredConfig(rs.getLong("id"), rs.getLong("account_id"), rs.getInt("cycle_start_day"), rs.getInt("effective_year"),
                        rs.getInt("effective_month"), rs.getTimestamp("created_at").toInstant()),
                accountId, cycleStartDay, effectiveYear, effectiveMonth, createdBy);
    }

    @Override
    public void delete(Long accountId, Long configId) {
        jdbc.update("DELETE FROM account_period_configs WHERE account_id = ? AND id = ?", accountId, configId);
    }
}
