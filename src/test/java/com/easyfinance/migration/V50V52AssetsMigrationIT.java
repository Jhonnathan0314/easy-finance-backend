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
 * EF-12 V50-V52 on an isolated schema with synthetic data: ADDITIVE (new tables and views only; every pre-existing table, constraint, index, trigger and view definition and every row is untouched, no backfill),
 * v_financial_events_v3 = v_financial_events_v2 when no capitalization / disposal exists, guards and immutability the services rely on, and re-runnable with rows present.
 */
@Testcontainers
class V50V52AssetsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String NEW_TABLES = "('assets','asset_ownership_versions','asset_valuations','asset_debt_links','asset_capitalizations','asset_disposals','asset_disposal_incomes')";
    private static final String NEW_VIEWS = "('v_asset_valuation_intervals','v_asset_ownership_intervals','v_financial_events_v3')";
    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' AND table_name NOT IN " + NEW_TABLES
            + " AND table_name NOT IN " + NEW_VIEWS + " ORDER BY table_name, ordinal_position";
    private static final String CONSTRAINTS = "SELECT conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint WHERE connamespace = 'public'::regnamespace "
            + "AND conrelid::regclass::text NOT IN " + NEW_TABLES + " ORDER BY 1";
    private static final String INDEXES = "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename NOT IN " + NEW_TABLES + " ORDER BY 1";
    private static final String TRIGGERS = "SELECT tgrelid::regclass::text || ':' || tgname FROM pg_trigger WHERE NOT tgisinternal AND tgrelid::regclass::text NOT IN " + NEW_TABLES + " ORDER BY 1";
    private static final String VIEWS = "SELECT viewname || ':' || md5(definition) FROM pg_views WHERE schemaname = 'public' AND viewname NOT IN " + NEW_VIEWS + " ORDER BY 1";
    private static final String ROWS = "SELECT 'expenses', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM expenses t UNION ALL SELECT 'incomes', COUNT(*), "
            + "COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM incomes t UNION ALL SELECT 'debts', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM debts t ORDER BY 1";

    @Test
    void migratesFromV49AsPureAdditionIsRerunnableAndGuardsTheRecords() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("49").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(49);
        assertThat(jdbc.queryForObject("SELECT to_regclass('assets') IS NULL AND to_regclass('v_financial_events_v3') IS NULL", Boolean.class)).isTrue();

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig12@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig12','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long icat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "I", "i", "INCOME", "ACTIVE");
        long ecat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "E", "e", "EXPENSE", "ACTIVE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "Debit", "debit", "DEBIT_CARD", "ACTIVE");
        long expense = 0;
        long income = 0;
        for (int i = 0; i < 4; i++) {
            income = jdbc.queryForObject("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,'ACTIVE') RETURNING id", Long.class,
                    acc, icat, part, "Income " + i, 1000 + i, LocalDate.of(2026, 11, 1 + i));
            expense = jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) "
                    + "VALUES (?,?,?,?,?,?,'COP',?,'PAID','ACTIVE','SIMPLE') RETURNING id", Long.class, acc, ecat, pm, part, "Expense " + i, 10 + i, LocalDate.of(2026, 11, 1 + i));
        }
        String structure = jdbc.queryForList(STRUCTURE).toString();
        List<String> constraints = jdbc.queryForList(CONSTRAINTS, String.class);
        List<String> indexes = jdbc.queryForList(INDEXES, String.class);
        List<String> triggers = jdbc.queryForList(TRIGGERS, String.class);
        List<String> views = jdbc.queryForList(VIEWS, String.class);
        String rows = jdbc.queryForList(ROWS).toString();

        Flyway.configure().dataSource(ds).target("52").load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('50','51','52') AND success", Integer.class)).isEqualTo(3);
        // ADDITIVE: nothing that existed changed
        assertThat(jdbc.queryForList(STRUCTURE).toString()).isEqualTo(structure);
        assertThat(jdbc.queryForList(CONSTRAINTS, String.class)).isEqualTo(constraints);
        assertThat(jdbc.queryForList(INDEXES, String.class)).isEqualTo(indexes);
        assertThat(jdbc.queryForList(TRIGGERS, String.class)).isEqualTo(triggers);
        assertThat(jdbc.queryForList(VIEWS, String.class)).isEqualTo(views);              // v_financial_events, v2, V41/V42/V49 views byte for byte
        assertThat(jdbc.queryForList(ROWS).toString()).isEqualTo(rows);
        for (String table : List.of("assets", "asset_ownership_versions", "asset_valuations", "asset_debt_links", "asset_capitalizations", "asset_disposals", "asset_disposal_incomes")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();                // no backfill
        }
        // v3 = v2 without capitalizations / disposals
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ?", Integer.class, acc)).isEqualTo(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v2 WHERE account_id = ?", Integer.class, acc));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT * FROM v_financial_events_v3 WHERE account_id = ? EXCEPT SELECT * FROM v_financial_events_v2 WHERE account_id = ?) x", Integer.class, acc, acc)).isZero();

        // guards the services rely on
        String insertAsset = "INSERT INTO assets (account_id, name, normalized_name, kind, scope, owner_participant_id, acquisition_date, acquisition_date_precision, declared_acquisition_cost, idempotency_key, request_hash) "
                + "VALUES (?,?,?,?,?,CAST(? AS bigint),CAST(? AS date),?,CAST(? AS numeric),?,'h')";
        jdbc.update(insertAsset, acc, "Casa", "casa", "REAL_ESTATE", "FAMILY", null, null, "UNKNOWN", null, "asset-key-0001");
        long asset = jdbc.queryForObject("SELECT id FROM assets WHERE account_id = ?", Long.class, acc);
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "Casa2", "casa", "REAL_ESTATE", "FAMILY", null, null, "UNKNOWN", null, "asset-key-0002")).hasMessageContaining("uq_assets_live_name");
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "A", "a", "BOAT", "FAMILY", null, null, "UNKNOWN", null, "asset-key-0003")).hasMessageContaining("chk_assets_kind");
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "B", "b", "VEHICLE", "INDIVIDUAL", null, null, "UNKNOWN", null, "asset-key-0004")).hasMessageContaining("chk_assets_owner");
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "C", "c", "VEHICLE", "FAMILY", null, "2026-01-01", "UNKNOWN", null, "asset-key-0005")).hasMessageContaining("chk_assets_acq_date");
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "D", "d", "VEHICLE", "FAMILY", null, null, "UNKNOWN", -1, "asset-key-0006")).hasMessageContaining("chk_assets_acq_cost");
        assertThatThrownBy(() -> jdbc.update(insertAsset, acc, "E", "e", "VEHICLE", "FAMILY", null, null, "UNKNOWN", null, "short")).hasMessageContaining("chk_assets_key");
        assertThatThrownBy(() -> jdbc.update(insertAsset, 999999L, "F", "f", "VEHICLE", "FAMILY", null, null, "UNKNOWN", null, "asset-key-0007")).hasMessageContaining("fk_assets_account");
        String insertValuation = "INSERT INTO asset_valuations (account_id, asset_id, valuation_date, amount, method, idempotency_key, request_hash) VALUES (?,?,?,?,?,?,'h')";
        jdbc.update(insertValuation, acc, asset, LocalDate.of(2026, 12, 1), 100, "APPRAISAL", "val-key-0001");
        assertThatThrownBy(() -> jdbc.update(insertValuation, acc, asset, LocalDate.of(2026, 12, 1), 200, "APPRAISAL", "val-key-0002")).hasMessageContaining("uq_asset_valuations_active_date");
        assertThatThrownBy(() -> jdbc.update(insertValuation, acc, asset, LocalDate.of(2026, 12, 2), -5, "APPRAISAL", "val-key-0003")).hasMessageContaining("chk_asset_valuations_amount");
        assertThatThrownBy(() -> jdbc.update(insertValuation, acc, asset, LocalDate.of(2026, 12, 2), 5, "GUESS", "val-key-0004")).hasMessageContaining("chk_asset_valuations_method");
        long other = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig12B','ACTIVE') RETURNING id", Long.class);
        assertThatThrownBy(() -> jdbc.update(insertValuation, other, asset, LocalDate.of(2026, 12, 2), 5, "APPRAISAL", "val-key-0005")).hasMessageContaining("fk_asset_valuations_asset");   // account scoping
        jdbc.update("INSERT INTO asset_ownership_versions (account_id, asset_id, effective_from, percent, idempotency_key, request_hash) VALUES (?,?,'2026-01-01',100,'own-key-0001','h')", acc, asset);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO asset_ownership_versions (account_id, asset_id, effective_from, percent, idempotency_key, request_hash) VALUES (?,?,'2026-02-01',101,'own-key-0002','h')", acc, asset))
                .hasMessageContaining("chk_asset_ownership_percent");
        String insertCap = "INSERT INTO asset_capitalizations (account_id, asset_id, treatment, expense_id, amount, capitalization_date, idempotency_key, request_hash) VALUES (?,?,?,?,?,'2026-12-01',?,'h')";
        long exp = expense;
        assertThatThrownBy(() -> jdbc.update(insertCap, other, asset, "IMPROVEMENT", exp, 5, "cap-key-0001")).hasMessageContaining("fk_asset_capitalizations_asset");
        assertThatThrownBy(() -> jdbc.update(insertCap, acc, asset, "RENOVATION", exp, 5, "cap-key-0002")).hasMessageContaining("chk_asset_capitalizations_treatment");
        assertThatThrownBy(() -> jdbc.update(insertCap, acc, asset, "IMPROVEMENT", exp, 0, "cap-key-0003")).hasMessageContaining("chk_asset_capitalizations_amount");
        jdbc.update(insertCap, acc, asset, "IMPROVEMENT", expense, 5, "cap-key-0004");
        // v3 now carries the overlay: reversal + asset row
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ? AND source_type = 'ASSET_CAPITALIZATION'", Integer.class, acc)).isEqualTo(2);
        // the previous application image knows nothing about assets: its writes keep working while asset rows exist (the guards live in the services)
        jdbc.update("UPDATE incomes SET description = 'edited by the previous image' WHERE id = ?", income);
        long incomeId = income;
        // immutability: only ACTIVE -> CANCELLED, never deleted
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_valuations SET amount = 5 WHERE account_id = ?", acc)).hasMessageContaining("trg_asset_records_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM asset_capitalizations WHERE account_id = ?", acc)).hasMessageContaining("trg_asset_records_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM expenses WHERE id = ?", exp)).hasMessageContaining("fk_asset_capitalizations_expense");
        jdbc.update("UPDATE asset_capitalizations SET status = 'CANCELLED', cancelled_at = NOW(), cancel_reason = 'test' WHERE account_id = ?", acc);
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_capitalizations SET status = 'ACTIVE', cancelled_at = NULL, cancel_reason = NULL WHERE account_id = ?", acc)).hasMessageContaining("trg_asset_records_immutable");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ? AND source_type = 'ASSET_CAPITALIZATION'", Integer.class, acc)).isZero();
        // disposals: valid percent / amounts, incomes are immutable
        long valuation = jdbc.queryForObject("SELECT id FROM asset_valuations WHERE asset_id = ?", Long.class, asset);
        String insertDisposal = "INSERT INTO asset_disposals (account_id, asset_id, disposal_date, percent_before, disposed_percent, valuation_id, valuation_amount, carrying_value, proceeds_amount, recovery_of_value, gain_loss, idempotency_key, request_hash) "
                + "VALUES (?,?,'2026-12-10',?,?,?,100,?,?,?,?,?,'h')";
        assertThatThrownBy(() -> jdbc.update(insertDisposal, acc, asset, 100, 120, valuation, 100, 50, 50, 0, "dis-key-0001")).hasMessageContaining("chk_asset_disposals_percent");
        jdbc.update(insertDisposal, acc, asset, 100, 50, valuation, 50, 60, 50, 10, "dis-key-0002");
        long disposal = jdbc.queryForObject("SELECT id FROM asset_disposals WHERE account_id = ?", Long.class, acc);
        jdbc.update("INSERT INTO asset_disposal_incomes (account_id, disposal_id, income_id, amount) VALUES (?,?,?,60)", acc, disposal, incomeId);
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_disposal_incomes SET amount = 1 WHERE account_id = ?", acc)).hasMessageContaining("trg_asset_disposal_incomes_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM asset_disposal_incomes WHERE account_id = ?", acc)).hasMessageContaining("trg_asset_disposal_incomes_immutable");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ? AND source_type = 'ASSET_DISPOSAL_INCOME'", Integer.class, acc)).isEqualTo(2);

        // re-runnable (twice) WITH rows present: same rows, same objects, nothing lost
        String assetRows = jdbc.queryForList("SELECT to_jsonb(a) j FROM assets a ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(d) j FROM asset_disposals d ORDER BY id").toString();
        for (String script : List.of("V50__assets_valuations_ownership.sql", "V51__asset_capitalizations_disposals.sql", "V52__asset_views.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration/" + script));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForList("SELECT to_jsonb(a) j FROM assets a ORDER BY id").toString() + jdbc.queryForList("SELECT to_jsonb(d) j FROM asset_disposals d ORDER BY id").toString()).isEqualTo(assetRows);
        assertThat(jdbc.queryForList(VIEWS, String.class)).isEqualTo(views);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_trigger WHERE NOT tgisinternal AND tgrelid = 'asset_valuations'::regclass", Integer.class)).isEqualTo(1);
        assertThat(Flyway.configure().dataSource(ds).target("52").load().migrate().migrationsExecuted).isZero();
    }
}
