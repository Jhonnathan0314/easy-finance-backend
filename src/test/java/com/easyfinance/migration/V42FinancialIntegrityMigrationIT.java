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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-09 integrity V42 (views only): from V41 with synthetic data, the origin of manual debts / receivables appears ONLY with an exact date, uncertain origins and installment
 * debts are untouched, no table changes, and the script can run again (twice) with identical results.
 */
@Testcontainers
class V42FinancialIntegrityMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String CHANGES = "SELECT 'D' k, debt_id id, change_date, delta, source_type FROM v_debt_principal_changes UNION ALL SELECT 'R', receivable_id, change_date, delta, source_type FROM v_receivable_principal_changes ORDER BY 1, 2, 3, 5";

    @Test
    void addsOriginRowsOnlyForExactDatesAndIsRerunnable() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("41").load().migrate();
        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig42@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig42','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        String insertDebt = "INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state%s) VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE'%s) RETURNING id";
        long plain = jdbc.queryForObject(String.format(insertDebt, "", ""), Long.class, acc, part, "Plain", 1000, 700, 1000, java.sql.Date.valueOf("2026-12-10"));   // 300 already paid
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,'INSTALLMENT',300,300,0,'COP','2026-12-12','ACTIVE')", acc, plain, part);
        String io = ", repayment_mode, periodic_interest_rate, interest_period";
        long exact = jdbc.queryForObject(String.format(insertDebt, io, ",'INTEREST_ONLY',0.02,'MONTHLY'"), Long.class, acc, part, "Exact", 500, 500, 500, java.sql.Date.valueOf("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',500,'2026-12-11','EXACT','NONE','ACTIVE')", acc, exact);
        long victor = jdbc.queryForObject(String.format(insertDebt, io, ",'INTEREST_ONLY',0.02,'MONTHLY'"), Long.class, acc, part, "Victor", 50_000_000, 50_000_000, 50_000_000, java.sql.Date.valueOf("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',30000000,NULL,'UNKNOWN','NONE','ACTIVE')", acc, victor);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',20000000,'2026-03-01','APPROXIMATE','NONE','ACTIVE')", acc, victor);
        long cp = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,'Juan','juan') RETURNING id", Long.class, acc);
        long recExact = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,'R1','ACTIVE',200,200) RETURNING id", Long.class, acc, cp, part);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect) VALUES (?,?,'OPENING_BALANCE',200,0,'2026-12-13','EXACT','NONE')", acc, recExact);
        long recUnknown = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,'R2','ACTIVE',90,90) RETURNING id", Long.class, acc, cp, part);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect) VALUES (?,?,'OPENING_BALANCE',90,0,NULL,'UNKNOWN','NONE')", acc, recUnknown);

        String dataBefore = jdbc.queryForList("SELECT to_jsonb(d) j FROM debts d ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(m) j FROM debt_capital_movements m ORDER BY id").toString()
                + jdbc.queryForList("SELECT to_jsonb(r) j FROM receivable_movements r ORDER BY id").toString();
        String structureBefore = jdbc.queryForList("SELECT table_name, column_name, data_type, is_nullable FROM information_schema.columns WHERE table_schema = 'public' AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('funds','fund_movements','fund_target_history') ORDER BY 1, 2").toString();
        int v41ChangeRows = jdbc.queryForObject("SELECT COUNT(*) FROM v_debt_principal_changes", Integer.class);   // payments only
        assertThat(v41ChangeRows).isEqualTo(1);

        Flyway.configure().dataSource(ds).target("42").load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '42' AND success", Integer.class)).isEqualTo(1);
        // the plain debt is born at its start date with the principal it had (remaining 700 + paid 300); the exact initial principal at its movement date; don Victor never
        assertThat(jdbc.queryForList("SELECT source_type, delta FROM v_debt_principal_changes WHERE debt_id = ? ORDER BY change_date", plain).toString()).contains("DEBT_ORIGIN").contains("1000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_debt_principal_changes WHERE debt_id = ?", Integer.class, exact)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_debt_principal_changes WHERE debt_id = ?", Integer.class, victor)).isEqualTo(0);   // uncertain: APPROXIMATE additional never reversed, initial undated
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_receivable_principal_changes WHERE receivable_id = ?", Integer.class, recExact)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_receivable_principal_changes WHERE receivable_id = ?", Integer.class, recUnknown)).isEqualTo(0);
        // events carry the same rows (the snapshots reconcile with the flows) and the don Victor rows keep their zero deltas
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(debt_delta), 0) FROM v_financial_events WHERE source_id = ? AND source_type = 'DEBT_CAPITAL_MOVEMENT'", java.math.BigDecimal.class, victor)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(debt_delta), 0) FROM v_financial_events WHERE account_id = ? AND event_date = '2026-12-10' AND source_type = 'DEBT'", java.math.BigDecimal.class, acc)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(receivable_delta), 0) FROM v_financial_events WHERE account_id = ? AND source_type = 'RECEIVABLE_MOVEMENT'", java.math.BigDecimal.class, acc)).isEqualByComparingTo("200");
        // views only: no data and no table changed
        assertThat(jdbc.queryForList("SELECT to_jsonb(d) j FROM debts d ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(m) j FROM debt_capital_movements m ORDER BY id").toString()
                + jdbc.queryForList("SELECT to_jsonb(r) j FROM receivable_movements r ORDER BY id").toString()).isEqualTo(dataBefore);
        assertThat(jdbc.queryForList("SELECT table_name, column_name, data_type, is_nullable FROM information_schema.columns WHERE table_schema = 'public' AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('funds','fund_movements','fund_target_history') ORDER BY 1, 2").toString()).isEqualTo(structureBefore);

        // re-runnable (twice) with the same results
        String changes = jdbc.queryForList(CHANGES).toString();
        String events = jdbc.queryForList("SELECT event_id, event_date, amount, debt_delta, receivable_delta FROM v_financial_events ORDER BY event_id").toString();
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V42__financial_origin_dates_and_integrity.sql"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        assertThat(jdbc.queryForList(CHANGES).toString()).isEqualTo(changes);
        assertThat(jdbc.queryForList("SELECT event_id, event_date, amount, debt_delta, receivable_delta FROM v_financial_events ORDER BY event_id").toString()).isEqualTo(events);
        assertThat(Flyway.configure().dataSource(ds).target("42").load().migrate().migrationsExecuted).isZero();
    }
}
