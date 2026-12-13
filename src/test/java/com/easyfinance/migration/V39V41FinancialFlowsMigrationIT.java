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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-09 V39-V41 on an isolated schema with synthetic data (a don Victor type debt with two NONE movements, a payment, an EF-08 reconciliation): additive (nullable columns only on
 * debt_capital_movements, debt_payments and balance_reconciliations), existing rows intact, no backfill, compatible with the previous image, re-runnable, with the guards the services rely on.
 */
@Testcontainers
class V39V41FinancialFlowsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final List<String> TOUCHED = List.of("debt_capital_movements", "debt_payments", "balance_reconciliations");
    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' "
            + "AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('debt_capital_movements','debt_payments','balance_reconciliations','funds','fund_movements','fund_target_history') ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint WHERE connamespace = 'public'::regnamespace "
            + "AND conrelid::regclass::text NOT IN ('debt_capital_movements','debt_payments','balance_reconciliations','funds','fund_movements','fund_target_history') ORDER BY 1";

    @Test
    void migratesFromV38AdditivelyAndKeepsExistingRowsIntact() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("38").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(38);

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig9@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig9','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "Debit", "debit", "DEBIT_CARD", "ACTIVE");
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL','Don Victor',50000000,50000000,50000000,'2026-01-01','ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, acc, part);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',30000000,NULL,'UNKNOWN','NONE','ACTIVE')", acc, debt);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',20000000,'2026-03-01','APPROXIMATE','NONE','ACTIVE')", acc, debt);
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,'INSTALLMENT',1000000,0,1000000,'COP','2026-11-01','ACTIVE')", acc, debt, part);
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Bank','bank','BANK_ACCOUNT') RETURNING id", Long.class, acc);
        String h = "a".repeat(64);
        jdbc.update("INSERT INTO balance_reconciliations (account_id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, movements_hash, plan_hash, completeness, status, idempotency_key, request_hash) "
                + "VALUES (?,?,'2026-12-18',100,90,10,?,?,'PARTIAL_EF09_PENDING','DIFFERENCE_OPEN','recon-key-001','h')", acc, fa, h, h);

        List<String> structureBefore = jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList();
        List<String> constraintsBefore = jdbc.queryForList(CONSTRAINTS, String.class);
        String movementsBefore = jdbc.queryForList("SELECT id, account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status FROM debt_capital_movements ORDER BY id").toString();
        String paymentsBefore = jdbc.queryForList("SELECT to_jsonb(p) AS j FROM debt_payments p ORDER BY id").toString();
        String reconBefore = jdbc.queryForList("SELECT id, declared_balance, computed_balance, difference, completeness, status FROM balance_reconciliations ORDER BY id").toString();

        Flyway.configure().dataSource(ds).target("41").load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('39','40','41') AND success", Integer.class)).isEqualTo(3);

        // untouched tables are identical; touched rows keep every value; nothing is backfilled
        assertThat(jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structureBefore);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraintsBefore);
        assertThat(jdbc.queryForList("SELECT id, account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status FROM debt_capital_movements ORDER BY id").toString()).isEqualTo(movementsBefore);
        assertThat(jdbc.queryForList("SELECT to_jsonb(p) - 'payment_method_id' AS j FROM debt_payments p ORDER BY id").toString()).isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForList("SELECT id, declared_balance, computed_balance, difference, completeness, status FROM balance_reconciliations ORDER BY id").toString()).isEqualTo(reconBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE payment_method_id IS NOT NULL OR participant_id IS NOT NULL OR cash_none_reason IS NOT NULL OR cash_reference_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE payment_method_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM balance_reconciliations WHERE limitations_json <> '[]'::jsonb", Integer.class)).isZero();
        // the new columns are all nullable (additive)
        for (String column : List.of("payment_method_id", "participant_id", "cash_none_reason", "cash_reference_kind", "cash_reference_id")) {
            assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_name = 'debt_capital_movements' AND column_name = ?", String.class, column)).isEqualTo("YES");
        }
        // the don Victor movements are NOT events with cash: they never reach the liquidity views
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_liquidity_movements WHERE source_type IN ('LOAN_DISBURSEMENT','RECEIVABLE_DISBURSEMENT','RECEIVABLE_COLLECTION')", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events WHERE source_type = 'DEBT_CAPITAL_MOVEMENT' AND cash_section = 'NONE'", Integer.class)).isEqualTo(2);
        for (String view : List.of("v_extra_cash_events", "v_debt_principal_changes", "v_receivable_principal_changes", "v_financial_events")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_views WHERE schemaname = 'public' AND viewname = ?", Integer.class, view)).as(view).isEqualTo(1);
        }

        // compatibility with the previous image: inserts that ignore the new columns keep working (and the old completeness value stays valid)
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',5,'2026-04-01','EXACT','NONE','ACTIVE')", acc, debt);
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,'INSTALLMENT',10,0,10,'COP','2026-11-02','ACTIVE')", acc, debt, part);
        jdbc.update("INSERT INTO balance_reconciliations (account_id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, movements_hash, plan_hash, completeness, status, idempotency_key, request_hash) "
                + "VALUES (?,?,'2026-12-19',100,90,10,?,?,'PARTIAL_EF09_PENDING','DIFFERENCE_OPEN','recon-key-002','h')", acc, fa, h, h);

        // guards
        String m = "INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, payment_method_id, participant_id, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',7,?,?,?,?,?,'ACTIVE')";
        assertThatThrownBy(() -> jdbc.update(m, acc, debt, LocalDate.of(2026, 12, 1), "EXACT", "CASH_INFLOW", null, part)).hasMessageContaining("chk_debt_capital_movements_cash_ready");
        assertThatThrownBy(() -> jdbc.update(m, acc, debt, LocalDate.of(2026, 12, 1), "APPROXIMATE", "CASH_INFLOW", pm, part)).hasMessageContaining("chk_debt_capital_movements_cash_ready");
        assertThatThrownBy(() -> jdbc.update(m, acc, debt, LocalDate.of(2026, 12, 1), "EXACT", "WIRE", pm, part)).hasMessageContaining("chk_debt_capital_movements_cash_effect");
        assertThat(jdbc.update(m, acc, debt, LocalDate.of(2026, 12, 1), "EXACT", "CASH_INFLOW", pm, part)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(m, acc, debt, LocalDate.of(2026, 12, 2), "EXACT", "CASH_INFLOW", pm + 1000, part)).hasMessageContaining("fk_debt_capital_movements_payment_method");
        assertThatThrownBy(() -> jdbc.update("UPDATE debt_payments SET payment_method_id = ?, cashflow_treatment = 'ALREADY_WITHHELD' WHERE account_id = ?", pm, acc)).hasMessageContaining("chk_debt_payments_method_cash_outflow");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO balance_reconciliations (account_id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, movements_hash, plan_hash, completeness, status, idempotency_key, request_hash) "
                + "VALUES (?,?,'2026-12-20',100,90,10,?,?,'WHATEVER','DIFFERENCE_OPEN','recon-key-003','h')", acc, fa, h, h)).hasMessageContaining("completeness");

        // re-runnable: the three scripts can run again (twice) with EF-09 data present and nothing changes
        String rows = jdbc.queryForList("SELECT * FROM debt_capital_movements ORDER BY id").toString() + jdbc.queryForList("SELECT * FROM debt_payments ORDER BY id").toString();
        for (String script : List.of("V39__debt_capital_movement_cash_inflow.sql", "V40__debt_payment_payment_method.sql", "V41__financial_events_and_liquidity_integration.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration/" + script));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForList("SELECT * FROM debt_capital_movements ORDER BY id").toString() + jdbc.queryForList("SELECT * FROM debt_payments ORDER BY id").toString()).isEqualTo(rows);
        assertThat(Flyway.configure().dataSource(ds).target("41").load().migrate().migrationsExecuted).isZero();
        assertThat(TOUCHED).hasSize(3);
    }
}
