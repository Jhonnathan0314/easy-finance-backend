package com.easyfinance.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-06: V29 -> V32 on an isolated schema with synthetic data. Additive only: existing tables, rows and constraints stay identical. */
@Testcontainers
class V30V32ReceivablesMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns "
            + "WHERE table_schema = 'public' AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('counterparties','receivables','receivable_movements','receivable_terms','receivable_idempotency_keys','budgets','account_period_configs','budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') "
            + "ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint "
            + "WHERE connamespace = 'public'::regnamespace AND conrelid::regclass::text NOT IN ('counterparties','receivables','receivable_movements','receivable_terms','receivable_idempotency_keys','budgets','account_period_configs','budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') "
            + "ORDER BY 1";

    @Test
    void migratesFromV29LeavingExistingStructureAndDataUntouched() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("29").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(29);

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig6@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_MEMBER", "ACTIVE");
        jdbc.update("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,'MANUAL','Deuda',500,500,'COP',500,'COP',?,'ACTIVE')",
                acc, part, LocalDate.of(2026, 2, 1));
        List<String> structureBefore = jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList();
        List<String> constraintsBefore = jdbc.queryForList(CONSTRAINTS, String.class);
        String debtsBefore = jdbc.queryForList("SELECT * FROM debts ORDER BY id").toString();
        String accountsBefore = jdbc.queryForList("SELECT * FROM accounts ORDER BY id").toString();

        Flyway.configure().dataSource(ds).target("32").load().migrate();

        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IN ('30','31','32') ORDER BY version::int", String.class))
                .containsExactly("30", "31", "32");
        assertThat(jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structureBefore);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraintsBefore);
        assertThat(jdbc.queryForList("SELECT * FROM debts ORDER BY id").toString()).isEqualTo(debtsBefore);
        assertThat(jdbc.queryForList("SELECT * FROM accounts ORDER BY id").toString()).isEqualTo(accountsBefore);
        for (String table : List.of("counterparties", "receivables", "receivable_movements", "receivable_terms", "receivable_idempotency_keys")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).as(table + " starts empty (no backfill)").isZero();
        }
        // idempotent re-run: nothing pending
        assertThat(Flyway.configure().dataSource(ds).target("32").load().migrate().migrationsExecuted).isZero();
    }
}
