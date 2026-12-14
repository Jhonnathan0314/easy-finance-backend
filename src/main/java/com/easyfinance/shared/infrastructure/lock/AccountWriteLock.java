package com.easyfinance.shared.infrastructure.lock;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * COR-04B global lock order for budget/impact/period writers of one account: (1) account row, (2) budget rows by id, (3) the V34 advisory lock, (4) everything else.
 * The budget period adaptation takes (1) as FOR NO KEY UPDATE; every writer that creates or changes budget impacts or debt payments takes it here as FOR SHARE FIRST
 * (shared among writers, so they do not serialise each other), which makes the two sides mutually exclusive without any lock-order inversion.
 */
@Component
public class AccountWriteLock {

    private final JdbcTemplate jdbc;

    public AccountWriteLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void lockShared(Long accountId) {
        jdbc.query("SELECT id FROM accounts WHERE id = ? FOR SHARE", rs -> {
        }, accountId);
    }

    public void lockWrite(Long accountId) {
        jdbc.query("SELECT id FROM accounts WHERE id = ? FOR UPDATE", rs -> {
        }, accountId);
    }
}
