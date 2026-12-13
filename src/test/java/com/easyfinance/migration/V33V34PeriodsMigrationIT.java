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
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-07: V32 -> V34 on an isolated schema with production-like synthetic data (56 budgets in one account, calendar months 2024-01..2028-08,
 * 8 accounts). Additive: nothing existing changes except the three new budget columns, which are backfilled with the calendar month.
 */
@Testcontainers
class V33V34PeriodsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String UNRELATED_STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns "
            + "WHERE table_schema = 'public' AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('account_period_configs','budgets','budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY table_name, ordinal_position";
    private static final String UNRELATED_CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint "
            + "WHERE connamespace = 'public'::regnamespace AND conrelid::regclass::text NOT IN ('account_period_configs','budgets','budget_period_adaptations','incomes','financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY 1";
    private static final String BUDGET_BUSINESS_DATA = "SELECT id, account_id, year, month, name, status, created_at, updated_at FROM budgets ORDER BY id";

    @Test
    void migratesProductionLikeDataAdditivelyAndIsRerunnable() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("32").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(32);

        long mainAccount = 0;
        for (int i = 1; i <= 8; i++) {
            long account = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?, 'ACTIVE') RETURNING id", Long.class, "Mig account " + i);
            if (i == 1) {
                mainAccount = account;
            }
        }
        for (YearMonth ym = YearMonth.of(2024, 1); !ym.isAfter(YearMonth.of(2028, 8)); ym = ym.plusMonths(1)) {
            jdbc.update("INSERT INTO budgets (account_id, year, month, name, status) VALUES (?,?,?,?, 'ACTIVE')", mainAccount, ym.getYear(), ym.getMonthValue(), "B " + ym);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets", Integer.class)).isEqualTo(56);
        long otherAccount = jdbc.queryForObject("SELECT MIN(id) FROM accounts WHERE id <> ?", Long.class, mainAccount);
        jdbc.update("INSERT INTO budgets (account_id, year, month, name, status) VALUES (?,?,?,?, 'CLOSED')", otherAccount, 2026, 12, "Other");

        List<String> structureBefore = jdbc.queryForList(UNRELATED_STRUCTURE).stream().map(Object::toString).toList();
        List<String> constraintsBefore = jdbc.queryForList(UNRELATED_CONSTRAINTS, String.class);
        String businessBefore = jdbc.queryForList(BUDGET_BUSINESS_DATA).toString();

        Flyway.configure().dataSource(ds).target("34").load().migrate();

        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IN ('33','34') ORDER BY version::int", String.class)).containsExactly("33", "34");
        assertThat(jdbc.queryForList(UNRELATED_STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structureBefore);
        assertThat(jdbc.queryForList(UNRELATED_CONSTRAINTS, String.class)).isEqualTo(constraintsBefore);
        assertThat(jdbc.queryForList(BUDGET_BUSINESS_DATA).toString()).isEqualTo(businessBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs", Integer.class)).as("no configuration is created").isZero();

        // backfill: every existing budget is its calendar month, including February of the leap year 2028
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT year, month, period_type, period_start, period_end FROM budgets");
        assertThat(rows).hasSize(57);
        for (Map<String, Object> row : rows) {
            YearMonth ym = YearMonth.of((Integer) row.get("year"), (Integer) row.get("month"));
            assertThat(row.get("period_type")).isEqualTo("CALENDAR_MONTH");
            assertThat(((java.sql.Date) row.get("period_start")).toLocalDate()).isEqualTo(ym.atDay(1));
            assertThat(((java.sql.Date) row.get("period_end")).toLocalDate()).isEqualTo(ym.atEndOfMonth());
        }
        assertThat(jdbc.queryForObject("SELECT period_end FROM budgets WHERE account_id = ? AND year = 2028 AND month = 2", java.sql.Date.class, mainAccount).toLocalDate())
                .isEqualTo(LocalDate.of(2028, 2, 29));
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_name='budgets' AND column_name='period_start'", String.class)).isEqualTo("NO");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_constraint WHERE conname = 'uq_budgets_account_year_month'", Integer.class)).as("label uniqueness is kept").isEqualTo(1);

        // legacy writers (no snapshot columns) still work and get the calendar month
        jdbc.update("INSERT INTO budgets (account_id, year, month, name, status) VALUES (?,?,?,?, 'ACTIVE')", mainAccount, 2028, 9, "legacy insert");
        assertThat(jdbc.queryForMap("SELECT period_type, period_start, period_end FROM budgets WHERE account_id = ? AND year = 2028 AND month = 9", mainAccount).toString())
                .contains("CALENDAR_MONTH").contains("2028-09-01").contains("2028-09-30");

        // idempotent re-run: Flyway has nothing pending and both scripts can be executed again without changing anything
        assertThat(Flyway.configure().dataSource(ds).target("34").load().migrate().migrationsExecuted).isZero();
        String dataBefore = jdbc.queryForList("SELECT * FROM budgets ORDER BY id").toString();
        for (String script : List.of("V33__account_period_configs.sql", "V34__budget_period_snapshot.sql")) {
            jdbc.execute(Files.readString(Path.of("src/main/resources/db/migration", script)));
        }
        assertThat(jdbc.queryForList("SELECT * FROM budgets ORDER BY id").toString()).isEqualTo(dataBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_trigger WHERE tgname IN ('trg_budgets_default_period','trg_budgets_period_no_overlap')", Integer.class)).isEqualTo(2);
    }

    @Test
    void constraintsAndOverlapGuardHold() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("34").load().migrate();
        long a = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Guard A','ACTIVE') RETURNING id", Long.class);
        long b = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Guard B','ACTIVE') RETURNING id", Long.class);

        // account_period_configs
        String insertConfig = "INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,?,?,?)";
        jdbc.update(insertConfig, a, 15, 2027, 1);
        assertThatThrownBy(() -> jdbc.update(insertConfig, a, 20, 2027, 1)).hasMessageContaining("uq_account_period_configs_effective");
        assertThatThrownBy(() -> jdbc.update(insertConfig, a, 0, 2027, 2)).hasMessageContaining("chk_account_period_configs_day");
        assertThatThrownBy(() -> jdbc.update(insertConfig, a, 29, 2027, 2)).hasMessageContaining("chk_account_period_configs_day");
        assertThatThrownBy(() -> jdbc.update(insertConfig, a, 10, 2027, 13)).hasMessageContaining("chk_account_period_configs_effective");
        assertThatThrownBy(() -> jdbc.update(insertConfig, a, 10, 1999, 1)).hasMessageContaining("chk_account_period_configs_effective");
        assertThatThrownBy(() -> jdbc.update(insertConfig, 999999L, 10, 2027, 2)).hasMessageContaining("fk_account_period_configs_account");
        jdbc.update(insertConfig, b, 15, 2027, 1); // another account may use the same validity

        // budgets snapshot constraints
        String insertBudget = "INSERT INTO budgets (account_id, year, month, status, period_type, period_start, period_end) VALUES (?,?,?, 'ACTIVE', ?, ?::date, ?::date)";
        jdbc.update(insertBudget, a, 2026, 12, "FINANCIAL_CYCLE", "2026-11-15", "2026-12-14");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 1, "WEEKLY", "2026-12-15", "2027-01-14")).hasMessageContaining("chk_budgets_period_type");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 1, "RETROSPECTIVE_CYCLE", "2026-12-15", "2027-01-14")).hasMessageContaining("chk_budgets_period_type");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 1, "FINANCIAL_CYCLE", "2027-01-14", "2026-12-15")).hasMessageContaining("chk_budgets_period_range");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 1, "FINANCIAL_CYCLE", "2026-12-15", "2027-03-30")).hasMessageContaining("chk_budgets_period_range");

        // contiguous snapshots are fine (end of one + 1 day = start of the next)
        jdbc.update(insertBudget, a, 2027, 1, "FINANCIAL_CYCLE", "2026-12-15", "2027-01-14");
        jdbc.update(insertBudget, a, 2027, 2, "FINANCIAL_CYCLE", "2027-01-15", "2027-02-14");

        // overlap guard (exclusion_violation 23P01 with the named constraint), on insert and on update, per account
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 3, "FINANCIAL_CYCLE", "2027-02-14", "2027-03-14"))
                .hasMessageContaining("ex_budgets_account_period_no_overlap");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 3, "CALENDAR_MONTH", "2027-02-01", "2027-02-28"))
                .hasMessageContaining("ex_budgets_account_period_no_overlap");
        assertThatThrownBy(() -> jdbc.update("UPDATE budgets SET period_end = '2027-01-20' WHERE account_id = ? AND year = 2026 AND month = 12", a))
                .hasMessageContaining("ex_budgets_account_period_no_overlap");
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 3, "FINANCIAL_CYCLE", "2027-02-14", "2027-03-14"))
                .hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class)
                .satisfies(ex -> assertThat(((org.postgresql.util.PSQLException) ex.getCause()).getSQLState()).isEqualTo("23P01"));
        jdbc.update(insertBudget, b, 2027, 1, "FINANCIAL_CYCLE", "2026-12-15", "2027-01-14"); // other account: no interference
        // same label is left to the label uniqueness constraint
        assertThatThrownBy(() -> jdbc.update(insertBudget, a, 2027, 1, "FINANCIAL_CYCLE", "2026-12-15", "2027-01-14"))
                .hasMessageContaining("uq_budgets_account_year_month");
        // a non-overlapping budget after a gap is fine
        jdbc.update(insertBudget, a, 2027, 6, "FINANCIAL_CYCLE", "2027-05-15", "2027-06-14");
        // renaming a budget (the common update) does not trip the guard against itself
        assertThat(jdbc.update("UPDATE budgets SET name = 'renamed' WHERE account_id = ? AND year = 2027 AND month = 1", a)).isEqualTo(1);
    }
}
