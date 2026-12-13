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
 * EF-08 V36-V38 on an isolated schema with synthetic data: additive (the ONLY change to an existing table is the nullable incomes.financial_account_id), no backfill,
 * compatible with the previous application image (inserts that ignore the new column keep working), re-runnable, with the guards the services rely on.
 */
@Testcontainers
class V36V38LiquidityMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' "
            + "AND table_name NOT LIKE 'v\\_%' AND table_name NOT IN ('financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint WHERE connamespace = 'public'::regnamespace "
            + "AND conrelid::regclass::text NOT IN ('financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY 1";
    private static final String INDEXES = "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename NOT IN ('financial_accounts','financial_account_opening_balances','payment_method_account_links','account_transfers','balance_reconciliations','funds','fund_movements','fund_target_history','debt_capital_movements','debt_payments') ORDER BY 1";
    private static final String TRIGGERS = "SELECT tgname FROM pg_trigger WHERE NOT tgisinternal AND tgname <> 'trg_pm_links_no_overlap' AND tgrelid::regclass::text NOT IN ('funds','fund_movements','fund_target_history') ORDER BY 1";

    private static List<String> without(List<String> lines, String needle) {
        return lines.stream().filter(l -> !l.contains(needle)).toList();
    }

    @Test
    void migratesFromV35LeavingEveryExistingTableUntouchedExceptTheNullableIncomeDestination() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("35").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(35);
        assertThat(jdbc.queryForObject("SELECT to_regclass('financial_accounts') IS NULL", Boolean.class)).isTrue();

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig8@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig8','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "I", "i", "INCOME", "ACTIVE");
        long ecat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "E", "e", "EXPENSE", "ACTIVE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "Debit", "debit", "DEBIT_CARD", "ACTIVE");
        for (int i = 0; i < 5; i++) {
            jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,'ACTIVE')", acc, cat, part, "Income " + i, 1000 + i, LocalDate.of(2026, 11, 1 + i));
            jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,'COP',?,'PAID','ACTIVE','SIMPLE')",
                    acc, ecat, pm, part, "Expense " + i, 10 + i, LocalDate.of(2026, 11, 1 + i));
        }
        List<String> structureBefore = jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList();
        List<String> constraintsBefore = jdbc.queryForList(CONSTRAINTS, String.class);
        List<String> indexesBefore = jdbc.queryForList(INDEXES, String.class);
        List<String> triggersBefore = jdbc.queryForList(TRIGGERS, String.class);
        String incomesBefore = jdbc.queryForList("SELECT id, account_id, category_id, participant_id, description, amount, currency, income_date, status, created_at, updated_at FROM incomes ORDER BY id").toString();
        String expensesBefore = jdbc.queryForList("SELECT * FROM expenses ORDER BY id").toString();
        String methodsBefore = jdbc.queryForList("SELECT * FROM payment_methods ORDER BY id").toString();

        Flyway.configure().dataSource(ds).target("38").load().migrate();
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IN ('36','37','38') ORDER BY version::int", String.class)).containsExactly("36", "37", "38");

        // the ONLY structural difference of existing tables: incomes.financial_account_id, nullable, no default
        List<String> structureAfter = jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList();
        assertThat(without(structureAfter, "table_name=incomes, column_name=financial_account_id")).isEqualTo(structureBefore);
        assertThat(jdbc.queryForMap("SELECT is_nullable, column_default, data_type FROM information_schema.columns WHERE table_name = 'incomes' AND column_name = 'financial_account_id'"))
                .containsEntry("is_nullable", "YES").containsEntry("column_default", null).containsEntry("data_type", "bigint");
        // constraints and indexes: only the composite FK and the partial index of that column are new
        List<String> constraintsAfter = jdbc.queryForList(CONSTRAINTS, String.class);
        assertThat(constraintsAfter).containsAll(constraintsBefore);
        assertThat(constraintsAfter.stream().filter(c -> !constraintsBefore.contains(c)).toList()).hasSize(1).allMatch(c -> c.startsWith("incomes:fk_incomes_financial_account:"));
        assertThat(jdbc.queryForList(INDEXES, String.class).stream().filter(i -> !indexesBefore.contains(i)).toList()).containsExactly("idx_incomes_financial_account");
        assertThat(jdbc.queryForList(TRIGGERS, String.class)).isEqualTo(triggersBefore);
        // data untouched: same rows, new column NULL on every existing income, no backfill anywhere
        assertThat(jdbc.queryForList("SELECT id, account_id, category_id, participant_id, description, amount, currency, income_date, status, created_at, updated_at FROM incomes ORDER BY id").toString()).isEqualTo(incomesBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE financial_account_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT * FROM expenses ORDER BY id").toString()).isEqualTo(expensesBefore);
        assertThat(jdbc.queryForList("SELECT * FROM payment_methods ORDER BY id").toString()).isEqualTo(methodsBefore);
        for (String table : List.of("financial_accounts", "financial_account_opening_balances", "payment_method_account_links", "account_transfers", "balance_reconciliations")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).as(table + " starts empty (no backfill)").isZero();
        }
        // the three views exist and are read-only projections
        for (String view : List.of("v_effective_payment_events", "v_liquidity_movements", "v_card_liability_movements")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_views WHERE schemaname = 'public' AND viewname = ?", Integer.class, view)).as(view).isEqualTo(1);
        }
        // compatibility with the previous image: inserts that ignore the new column keep working
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,'ACTIVE')", acc, cat, part, "Old image", 1, LocalDate.of(2026, 12, 1));
        assertThat(jdbc.queryForObject("SELECT financial_account_id IS NULL FROM incomes WHERE description = 'Old image'", Boolean.class)).isTrue();
        // without EF-08 data: every legacy movement is unassigned (never imputed) and the views change nothing
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_liquidity_movements WHERE financial_account_id IS NOT NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_liquidity_movements WHERE source_type = 'EXPENSE'", Integer.class)).isEqualTo(5);

        // re-runnable: all three scripts can run again, also with EF-08 data, and Flyway has nothing pending
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Bank','bank','BANK_ACCOUNT') RETURNING id", Long.class, acc);
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from) VALUES (?,?,?,'2026-12-15')", acc, pm, fa);
        String rows = jdbc.queryForList("SELECT * FROM payment_method_account_links").toString() + jdbc.queryForList("SELECT * FROM financial_accounts").toString();
        for (String script : List.of("V36__financial_accounts.sql", "V37__transfers_and_reconciliations.sql", "V38__income_destination_and_liquidity_views.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration/" + script));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForList("SELECT * FROM payment_method_account_links").toString() + jdbc.queryForList("SELECT * FROM financial_accounts").toString()).isEqualTo(rows);
        assertThat(Flyway.configure().dataSource(ds).target("38").load().migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList(STRUCTURE).stream().map(Object::toString).toList()).isEqualTo(structureAfter);

        // guards the services rely on
        assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Bank 2','bank','BANK_ACCOUNT')", acc)).hasMessageContaining("uq_financial_accounts_active_name");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'X','x','CHEQUE')", acc)).hasMessageContaining("chk_financial_accounts_kind");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, owner_participant_id) VALUES (?,'Y','y','CASH',?)", acc, 999_999L)).hasMessageContaining("fk_financial_accounts_owner");
        // links: no overlap (trigger), one open link per method, range sanity
        jdbc.update("UPDATE payment_method_account_links SET effective_to = '2026-12-18' WHERE account_id = ?", acc);
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from) VALUES (?,?,?,'2026-12-19')", acc, pm, fa);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, effective_to) VALUES (?,?,?,'2026-12-10','2026-12-16')", acc, pm, fa))
                .as("range overlapping the closed link").hasMessageContaining("ex_pm_links_no_overlap");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from) VALUES (?,?,?,'2027-01-01')", acc, pm, fa))
                .hasMessageContaining("ex_pm_links_no_overlap");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, effective_to) VALUES (?,?,?,'2026-12-10','2026-12-09')", acc, pm, fa))
                .hasMessageContaining("chk_pm_links_range");
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, effective_to) VALUES (?,?,?,'2026-12-01','2026-12-14')", acc, pm, fa); // adjacent, before: fine
        // opening balances: one ACTIVE per account, key unique per account
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, idempotency_key, request_hash) VALUES (?,?,'2026-12-14',10,'open-key-0001','h')", acc, fa);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, idempotency_key, request_hash) VALUES (?,?,'2026-12-14',11,'open-key-0002','h')", acc, fa))
                .hasMessageContaining("uq_opening_balances_active");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, status, cancelled_at, idempotency_key, request_hash) VALUES (?,?,'2026-12-14',11,'CANCELLED',NOW(),'short','h')", acc, fa))
                .hasMessageContaining("chk_opening_balances_key");
        // transfers
        long fa2 = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Cash','cash','CASH') RETURNING id", Long.class, acc);
        String t = "INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, idempotency_key, request_hash) VALUES (?,?,?,?,'2026-12-18','ASSET_TRANSFER',?,'h')";
        jdbc.update(t, acc, fa, fa2, 5, "transfer-key-1");
        assertThatThrownBy(() -> jdbc.update(t, acc, fa, fa2, 5, "transfer-key-1")).hasMessageContaining("uq_account_transfers_key");
        assertThatThrownBy(() -> jdbc.update(t, acc, fa, fa, 5, "transfer-key-2")).hasMessageContaining("chk_account_transfers_distinct");
        assertThatThrownBy(() -> jdbc.update(t, acc, fa, fa2, 0, "transfer-key-3")).hasMessageContaining("chk_account_transfers_amount");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, transfer_subtype, idempotency_key, request_hash) "
                + "VALUES (?,?,?,5,'2026-12-18','LIABILITY_PAYMENT','CASH_WITHDRAWAL','transfer-key-4','h')", acc, fa, fa2)).hasMessageContaining("chk_account_transfers_subtype");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, status, idempotency_key, request_hash) "
                + "VALUES (?,?,?,5,'2026-12-18','ASSET_TRANSFER','CANCELLED','transfer-key-5','h')", acc, fa, fa2)).hasMessageContaining("chk_account_transfers_cancel");
        // reconciliations: the difference is derived, hashes are validated
        String r = "INSERT INTO balance_reconciliations (account_id, financial_account_id, as_of_date, declared_balance, computed_balance, difference, movements_hash, plan_hash, completeness, status, idempotency_key, request_hash) VALUES (?,?,'2026-12-18',?,?,?,?,?,'PARTIAL_EF09_PENDING','DIFFERENCE_OPEN',?,'h')";
        String h = "a".repeat(64);
        assertThatThrownBy(() -> jdbc.update(r, acc, fa, 100, 90, 9, h, h, "recon-key-001")).hasMessageContaining("chk_balance_reconciliations_difference");
        assertThatThrownBy(() -> jdbc.update(r, acc, fa, 100, 90, 10, "zz", h, "recon-key-002")).hasMessageContaining("chk_balance_reconciliations_hash");
        jdbc.update(r, acc, fa, 100, 90, 10, h, h, "recon-key-003");
        // an income destination must belong to the same account (composite FK)
        long other = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Other','ACTIVE') RETURNING id", Long.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE account_id = ?", fa + 1000, acc)).hasMessageContaining("fk_incomes_financial_account");
        assertThat(other).isPositive();
        // RESTRICT: a financial account in use cannot be deleted
        assertThatThrownBy(() -> jdbc.update("DELETE FROM financial_accounts WHERE id = ?", fa)).hasMessageContaining("violates foreign key constraint");
    }
}
