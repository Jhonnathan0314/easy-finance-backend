package com.easyfinance.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V66 is additive and exposes an optional card-closing liquidity outflow without an income/expense row. */
@Testcontainers
class V66CardSettlementMigrationIT {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void createsAnIdempotentSettlementEventWithoutChangingCardDebtEvents() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("65").load().migrate();
        long account = jdbc.queryForObject("INSERT INTO accounts(name,status) VALUES('V66','ACTIVE') RETURNING id", Long.class);
        long financial = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind) VALUES(?,?,?,'BANK_ACCOUNT') RETURNING id", Long.class, account, "Banco", "banco");
        long card = jdbc.queryForObject("INSERT INTO payment_methods(account_id,name,normalized_name,type) VALUES(?,?,?,'CREDIT_CARD') RETURNING id", Long.class, account, "Visa", "visa");
        Flyway.configure().dataSource(ds).target("66").load().migrate();

        long settlement = jdbc.queryForObject("INSERT INTO card_settlements(account_id,financial_account_id,payment_method_id,settlement_date,amount,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?) RETURNING id",
                Long.class, account, financial, card, LocalDate.of(2026, 12, 16), 1234.50, "v66-key-0001", "hash");
        assertThat(jdbc.queryForObject("SELECT signed_amount FROM v_liquidity_movements_v2 WHERE source_type='CARD_SETTLEMENT' AND source_id=?", java.math.BigDecimal.class, settlement)).isEqualByComparingTo("-1234.50");
        assertThat(jdbc.queryForObject("SELECT liquidity_delta FROM v_financial_events_v4 WHERE source_type='CARD_SETTLEMENT' AND source_id=?", java.math.BigDecimal.class, settlement)).isEqualByComparingTo("-1234.50");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v4 WHERE source_type='CARD_SETTLEMENT' AND source_id=? AND consumption_amount <> 0", Long.class, settlement)).isZero();
        assertThatThrownBy(() -> jdbc.update("INSERT INTO card_settlements(account_id,financial_account_id,payment_method_id,settlement_date,amount,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?)",
                account, financial, card, LocalDate.of(2026, 12, 16), 1234.50, "v66-key-0001", "hash"))
                .hasMessageContaining("uq_card_settlements_idempotency");
    }
}
