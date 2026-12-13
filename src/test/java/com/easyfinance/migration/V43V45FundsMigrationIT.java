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
 * EF-10 V43-V45 on an isolated schema with synthetic data: ADDITIVE (new tables and new views only: every existing table, constraint, index, trigger and view definition is byte for byte the same,
 * every existing row intact, no backfill), compatible with the previous application image (its writes keep working with fund rows present), re-runnable, with the guards the services rely on,
 * and the documented rollback (drop only when empty).
 */
@Testcontainers
class V43V45FundsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String FUND_TABLES = "('funds','fund_movements','fund_target_history')";
    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' AND table_name NOT IN " + FUND_TABLES
            + " AND table_name NOT IN ('v_fund_balances','v_fund_expense_coverage') ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint WHERE connamespace = 'public'::regnamespace "
            + "AND conrelid::regclass::text NOT IN " + FUND_TABLES + " ORDER BY 1";
    private static final String INDEXES = "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename NOT IN " + FUND_TABLES + " ORDER BY 1";
    private static final String TRIGGERS = "SELECT tgrelid::regclass::text || ':' || tgname FROM pg_trigger WHERE NOT tgisinternal AND tgrelid::regclass::text NOT IN " + FUND_TABLES + " ORDER BY 1";
    private static final String VIEWS = "SELECT viewname || ':' || md5(definition) FROM pg_views WHERE schemaname = 'public' AND viewname NOT IN ('v_fund_balances','v_fund_expense_coverage') ORDER BY 1";
    private static final String ROWS = "SELECT 'users', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM users t UNION ALL SELECT 'expenses', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM expenses t "
            + "UNION ALL SELECT 'incomes', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM incomes t UNION ALL SELECT 'account_transfers', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM account_transfers t "
            + "UNION ALL SELECT 'financial_accounts', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM financial_accounts t ORDER BY 1";

    private static final String DOWN = """
            DO $$
            BEGIN
                IF EXISTS (SELECT 1 FROM fund_movements) OR EXISTS (SELECT 1 FROM funds) OR EXISTS (SELECT 1 FROM fund_target_history) THEN
                    RAISE EXCEPTION 'EF-10 down refused: there are fund rows (keep the tables)';
                END IF;
            END $$;
            DROP VIEW IF EXISTS v_fund_expense_coverage;
            DROP VIEW IF EXISTS v_fund_balances;
            DROP TABLE IF EXISTS fund_movements;
            DROP TABLE IF EXISTS fund_target_history;
            DROP TABLE IF EXISTS funds;
            DROP FUNCTION IF EXISTS fund_movements_check_balance();
            DROP FUNCTION IF EXISTS fund_movements_immutable();
            DROP FUNCTION IF EXISTS fund_target_history_immutable();
            """;

    @Test
    void migratesFromV42AsPureAdditionAndIsRerunnable() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("42").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(42);
        assertThat(jdbc.queryForObject("SELECT to_regclass('funds') IS NULL AND to_regclass('fund_movements') IS NULL", Boolean.class)).isTrue();

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig10@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig10','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "I", "i", "INCOME", "ACTIVE");
        long ecat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "E", "e", "EXPENSE", "ACTIVE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "Debit", "debit", "DEBIT_CARD", "ACTIVE");
        long fa1 = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Banco','banco','BANK_ACCOUNT') RETURNING id", Long.class, acc);
        long fa2 = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Caja','caja','CASH') RETURNING id", Long.class, acc);
        long expense = 0;
        for (int i = 0; i < 5; i++) {
            jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,'ACTIVE')", acc, cat, part, "Income " + i, 1000 + i, LocalDate.of(2026, 11, 1 + i));
            expense = jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) "
                    + "VALUES (?,?,?,?,?,?,'COP',?,'PAID','ACTIVE','SIMPLE') RETURNING id", Long.class, acc, ecat, pm, part, "Expense " + i, 10 + i, LocalDate.of(2026, 11, 1 + i));
        }
        long transfer = jdbc.queryForObject("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, idempotency_key, request_hash) "
                + "VALUES (?,?,?,500,'2026-12-18','ASSET_TRANSFER','mig-transfer-1','h') RETURNING id", Long.class, acc, fa1, fa2);

        String structure = jdbc.queryForList(STRUCTURE).toString();
        List<String> constraints = jdbc.queryForList(CONSTRAINTS, String.class);
        List<String> indexes = jdbc.queryForList(INDEXES, String.class);
        List<String> triggers = jdbc.queryForList(TRIGGERS, String.class);
        List<String> views = jdbc.queryForList(VIEWS, String.class);
        String rows = jdbc.queryForList(ROWS).toString();
        assertThat(views).contains(views.stream().filter(v -> v.startsWith("v_financial_events:")).findFirst().orElseThrow());

        Flyway.configure().dataSource(ds).target("45").load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('43','44','45') AND success", Integer.class)).isEqualTo(3);

        // ADDITIVE: nothing that existed changed (tables, constraints, indexes, triggers, view definitions, rows)
        assertThat(jdbc.queryForList(STRUCTURE).toString()).isEqualTo(structure);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraints);
        assertThat(jdbc.queryForList(INDEXES, String.class)).isEqualTo(indexes);
        assertThat(jdbc.queryForList(TRIGGERS, String.class)).isEqualTo(triggers);
        assertThat(jdbc.queryForList(VIEWS, String.class)).isEqualTo(views);                 // v_financial_events, v_liquidity_movements, ... byte for byte
        assertThat(jdbc.queryForList(ROWS).toString()).isEqualTo(rows);
        // new objects only, empty (no backfill)
        for (String table : List.of("funds", "fund_movements", "fund_target_history")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_fund_balances", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_fund_expense_coverage", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events WHERE account_id = ?", Integer.class, acc)).isGreaterThan(0);

        // guards the services rely on
        jdbc.update("INSERT INTO funds (account_id, name, normalized_name, kind, scope, idempotency_key, request_hash) VALUES (?,'SOAT','soat','CONTINGENCY','FAMILY','fund-key-0001','h')", acc);
        long fund = jdbc.queryForObject("SELECT id FROM funds WHERE account_id = ?", Long.class, acc);
        String insertFund = "INSERT INTO funds (account_id, name, normalized_name, kind, scope, owner_participant_id, target_amount, target_date, target_date_precision, expected_amount, recurrence_months, idempotency_key, request_hash) "
                + "VALUES (?,?,?,?,?,CAST(? AS bigint),CAST(? AS numeric),CAST(? AS date),?,CAST(? AS numeric),CAST(? AS int),?,'h')";
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Dup", "soat", "CONTINGENCY", "FAMILY", null, null, null, "NONE", null, null, "fund-key-0002")).hasMessageContaining("uq_funds_live_name");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Own", "own", "CONTINGENCY", "INDIVIDUAL", null, null, null, "NONE", null, null, "fund-key-0003")).hasMessageContaining("chk_funds_owner");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Own2", "own2", "CONTINGENCY", "FAMILY", part, null, null, "NONE", null, null, "fund-key-0004")).hasMessageContaining("chk_funds_owner");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Rec", "rec", "RECURRING", "FAMILY", null, 100, "2027-01-01", "EXACT", null, null, "fund-key-0005")).hasMessageContaining("chk_funds_recurring");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Date", "date", "CONTINGENCY", "FAMILY", null, 100, null, "EXACT", null, null, "fund-key-0006")).hasMessageContaining("chk_funds_target_date");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "Amt", "amt", "CONTINGENCY", "FAMILY", null, 0, null, "NONE", null, null, "fund-key-0007")).hasMessageContaining("chk_funds_target_amount");
        assertThatThrownBy(() -> jdbc.update(insertFund, acc, "K", "k", "CONTINGENCY", "FAMILY", null, null, null, "NONE", null, null, "fund-key-0001")).hasMessageContaining("uq_funds_key");
        assertThatThrownBy(() -> jdbc.update(insertFund, 999999L, "Iso", "iso", "CONTINGENCY", "FAMILY", null, null, null, "NONE", null, null, "fund-key-0008")).hasMessageContaining("fk_funds_account");
        // account scoping: a movement cannot reference a transfer / expense of another account
        long other = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig10B','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", other, part, "ACCOUNT_ADMIN", "ACTIVE");
        String insertMovement = "INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, funding_mode, transfer_id, expense_id, participant_id, idempotency_key, request_hash) VALUES (?,?,?,?,DATE '2026-12-19',?,?,?,?,?,'h')";
        assertThatThrownBy(() -> jdbc.update(insertMovement, other, fund, "CONTRIBUTION", 10, "VIRTUAL", null, null, part, "mov-key-0001")).hasMessageContaining("fk_fund_movements_fund");
        long fExpense = expense;
        assertThatThrownBy(() -> jdbc.update(insertMovement, other, fund, "UTILIZATION", 10, "VIRTUAL", null, fExpense, part, "mov-key-0002")).isInstanceOf(Exception.class);
        jdbc.update(insertMovement, acc, fund, "CONTRIBUTION", 500, "VIRTUAL", null, null, part, "mov-key-0003");
        jdbc.update(insertMovement, acc, fund, "UTILIZATION", 100, "VIRTUAL", null, expense, part, "mov-key-0004");
        // the previous application image knows nothing about funds: every write it does keeps working while fund rows exist
        jdbc.update("UPDATE expenses SET description = 'edited by the previous image', status = 'CANCELLED' WHERE id = ?", expense);
        jdbc.update("UPDATE account_transfers SET status = 'CANCELLED', cancelled_at = NOW(), cancel_reason = 'previous image' WHERE id = ?", transfer);
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,'ACTIVE')", acc, cat, part, "Old image", 5, LocalDate.of(2026, 12, 1));
        jdbc.update("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, idempotency_key, request_hash) VALUES (?,?,?,5,'2026-12-18','ASSET_TRANSFER','mig-transfer-2','h')", acc, fa1, fa2);
        // the balance backstop of the database
        assertThatThrownBy(() -> jdbc.update(insertMovement, acc, fund, "WITHDRAWAL", 401, "VIRTUAL", null, null, part, "mov-key-0005")).hasMessageContaining("trg_fund_movements_balance");
        assertThat(jdbc.queryForObject("SELECT balance FROM v_fund_balances WHERE fund_id = ?", java.math.BigDecimal.class, fund)).isEqualByComparingTo("400");

        // re-runnable (twice) WITH rows present: same structure, same rows, nothing lost
        String fundRows = jdbc.queryForList("SELECT to_jsonb(m) j FROM fund_movements m ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(f) j FROM funds f ORDER BY id").toString();
        for (String script : List.of("V43__funds.sql", "V44__fund_movements.sql", "V45__fund_views.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration/" + script));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForList("SELECT to_jsonb(m) j FROM fund_movements m ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(f) j FROM funds f ORDER BY id").toString()).isEqualTo(fundRows);
        assertThat(jdbc.queryForList(VIEWS, String.class)).isEqualTo(views);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_trigger WHERE NOT tgisinternal AND tgrelid = 'fund_movements'::regclass", Integer.class)).isEqualTo(3);
        assertThatThrownBy(() -> jdbc.update(insertMovement, acc, fund, "WITHDRAWAL", 401, "VIRTUAL", null, null, part, "mov-key-0006")).hasMessageContaining("trg_fund_movements_balance");
        assertThat(Flyway.configure().dataSource(ds).target("45").load().migrate().migrationsExecuted).isZero();

        // rollback: refused while fund rows exist (the tables stay), allowed when empty and then everything pre-existing is as before
        assertThatThrownBy(() -> jdbc.execute(DOWN)).hasMessageContaining("EF-10 down refused");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements", Integer.class)).isEqualTo(2);
        jdbc.execute("ALTER TABLE fund_movements DISABLE TRIGGER USER");      // test cleanup only: rows of the test are removed to exercise the empty down path
        jdbc.update("DELETE FROM fund_movements");
        jdbc.update("DELETE FROM funds");
        jdbc.execute(DOWN);
        assertThat(jdbc.queryForObject("SELECT to_regclass('funds') IS NULL AND to_regclass('fund_movements') IS NULL AND to_regclass('v_fund_balances') IS NULL", Boolean.class)).isTrue();
        assertThat(jdbc.queryForList(STRUCTURE).toString()).isEqualTo(structure);
        assertThat(jdbc.queryForList(VIEWS, String.class)).isEqualTo(views);
    }
}
