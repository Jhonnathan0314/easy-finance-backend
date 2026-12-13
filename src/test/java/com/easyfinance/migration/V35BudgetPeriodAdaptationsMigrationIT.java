package com.easyfinance.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** COR-04B V35: additive (one new table, nothing else changes), re-runnable, with the guards the apply relies on. */
@Testcontainers
class V35BudgetPeriodAdaptationsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns "
            + "WHERE table_schema = 'public' AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint "
            + "WHERE connamespace = 'public'::regnamespace AND conrelid::regclass::text NOT IN ('budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY 1";
    private static final String TRIGGERS = "SELECT tgname FROM pg_trigger WHERE NOT tgisinternal AND tgname <> 'trg_pm_links_no_overlap' AND tgrelid::regclass::text NOT IN ('funds','fund_movements','fund_target_history') ORDER BY 1";

    @Test
    void migratesV34DataAdditivelyAndIsRerunnable() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("34").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(34);
        assertThat(jdbc.queryForObject("SELECT to_regclass('budget_period_adaptations') IS NULL", Boolean.class)).isTrue();

        long account = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig', 'ACTIVE') RETURNING id", Long.class);
        for (YearMonth ym = YearMonth.of(2026, 1); !ym.isAfter(YearMonth.of(2028, 8)); ym = ym.plusMonths(1)) {
            jdbc.update("INSERT INTO budgets (account_id, year, month, name, status) VALUES (?,?,?,?, 'ACTIVE')", account, ym.getYear(), ym.getMonthValue(), "B " + ym);
        }
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,15,2027,1)", account);
        List<String> structure = jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList();
        List<String> constraints = jdbc.queryForList(CONSTRAINTS, String.class);
        List<String> triggers = jdbc.queryForList(TRIGGERS, String.class);
        String budgets = jdbc.queryForList("SELECT * FROM budgets ORDER BY id").toString();

        Flyway.configure().dataSource(ds).target("35").load().migrate();
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '35'", Boolean.class)).isTrue();

        // additive: nothing existing changed
        assertThat(jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structure);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraints);
        assertThat(jdbc.queryForList(TRIGGERS, String.class)).isEqualTo(triggers);
        assertThat(jdbc.queryForList("SELECT * FROM budgets ORDER BY id").toString()).isEqualTo(budgets);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_period_adaptations", Integer.class)).as("the migration applies nothing").isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs", Integer.class)).isEqualTo(1);

        // re-runnable: the script can be executed again (also with data) and Flyway has nothing pending
        String hash = "a".repeat(64);
        jdbc.update("INSERT INTO budget_period_adaptations (account_id, plan_hash, applied_by, items_count, summary_json) VALUES (?,?,?,?, '{\"adapted\":[]}'::jsonb)", account, hash, null, 0);
        String rows = jdbc.queryForList("SELECT * FROM budget_period_adaptations").toString();
        String script = Files.readString(Path.of("src/main/resources/db/migration/V35__budget_period_adaptations.sql"));
        jdbc.execute(script);
        jdbc.execute(script);
        assertThat(jdbc.queryForList("SELECT * FROM budget_period_adaptations").toString()).isEqualTo(rows);
        assertThat(Flyway.configure().dataSource(ds).target("35").load().migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structure);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraints);

        // guards used by the apply: idempotency key, hash format, FK, counts
        String insert = "INSERT INTO budget_period_adaptations (account_id, plan_hash, items_count, summary_json) VALUES (?,?,?, '{}'::jsonb)";
        assertThatThrownBy(() -> jdbc.update(insert, account, hash, 1)).hasMessageContaining("uq_budget_period_adaptations_account_hash");
        long other = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Other', 'ACTIVE') RETURNING id", Long.class);
        jdbc.update(insert, other, hash, 1); // the same hash in another account is a different plan
        assertThatThrownBy(() -> jdbc.update(insert, account, "XYZ", 1)).hasMessageContaining("chk_budget_period_adaptations_hash");
        assertThatThrownBy(() -> jdbc.update(insert, account, "b".repeat(64).toUpperCase(), 1)).hasMessageContaining("chk_budget_period_adaptations_hash");
        assertThatThrownBy(() -> jdbc.update(insert, account, "c".repeat(64), -1)).hasMessageContaining("chk_budget_period_adaptations_items");
        assertThatThrownBy(() -> jdbc.update(insert, 999_999L, "d".repeat(64), 1)).hasMessageContaining("fk_budget_period_adaptations_account");
        assertThat(jdbc.queryForObject("SELECT applied_at IS NOT NULL FROM budget_period_adaptations WHERE account_id = ?", Boolean.class, account)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'idx_budget_period_adaptations_account'", Integer.class)).isEqualTo(1);
    }
}
