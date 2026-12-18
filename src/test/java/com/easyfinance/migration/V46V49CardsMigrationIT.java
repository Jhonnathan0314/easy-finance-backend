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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-11 V46-V49 on an isolated schema with synthetic data: ADDITIVE (new tables, new views, two nullable columns in the fund tables; every pre-existing view definition byte for byte the same, every row intact,
 * no backfill), re-runnable, compatible with the previous image (legacy views still answer, fund rows without card links keep working), and the immutability / overlap guards.
 */
@Testcontainers
class V46V49CardsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String NEW_TABLES = "('card_terms','card_opening_composition','card_statements','card_movements','card_statement_reconciliations')";
    private static final String EF12_TABLES = "('assets','asset_ownership_versions','asset_valuations','asset_debt_links','asset_capitalizations','asset_disposals','asset_disposal_incomes')";
    private static final String EF12_VIEWS = "('v_asset_valuation_intervals','v_asset_ownership_intervals','v_financial_events_v3')";
    private static final String EF13_TABLES = "('projects','project_stages','project_budget_lines','project_budget_revisions','project_expense_allocations','project_commitments','project_commitment_allocations','project_financing_plans','project_financing_operations','project_asset_links')";
    private static final String EF13_VIEWS = "('v_project_budget_status')";
    private static final String EF14_TABLES = "('fund_goal_profiles','fund_goal_revisions')";
    private static final String EF14_VIEWS = "('v_savings_goal_status')";
    private static final String EF18_TABLES = "('recurrence_rules','recurrence_occurrences','financial_alerts','financial_alert_recipients','alert_preferences')";
    private static final String V66_TABLES = "('card_settlements','import_batches')";
    private static final String V66_VIEWS = "('v_liquidity_movements_v2','v_financial_events_v4')";
    private static final String STRUCTURE = "SELECT table_name, column_name, data_type, is_nullable, column_default FROM information_schema.columns WHERE table_schema = 'public' AND NOT (table_name IN ('expenses','incomes','debt_payments') AND column_name IN ('idempotency_key','request_hash')) AND NOT (table_name = 'incomes' AND column_name IN ('assigned_period_year','assigned_period_month')) AND NOT (table_name = 'categories' AND column_name = 'parent_category_id') AND NOT (table_name = 'sub_budgets' AND column_name = 'category_scope') AND NOT (table_name = 'debts' AND column_name IN ('include_in_budget','budget_category_id')) AND table_name NOT IN " + NEW_TABLES
            + " AND table_name NOT IN " + EF12_TABLES + " AND table_name NOT IN " + EF13_TABLES + " AND table_name NOT IN " + EF14_TABLES + " AND table_name NOT IN " + EF18_TABLES + " AND table_name NOT IN " + V66_TABLES + " AND table_name NOT IN " + EF12_VIEWS + " AND table_name NOT IN " + EF13_VIEWS + " AND table_name NOT IN " + EF14_VIEWS + " AND table_name NOT IN " + V66_VIEWS + " AND table_name NOT IN (SELECT viewname FROM pg_views WHERE schemaname = 'public' AND (viewname LIKE 'v\\_card\\_%' OR viewname LIKE '%\\_v2')) AND NOT (table_name IN ('funds','fund_movements') AND column_name IN ('card_financial_account_id','card_payment_transfer_id')) ORDER BY table_name, ordinal_position";
    private static final String VIEWS_OLD = "SELECT viewname || ':' || md5(definition) FROM pg_views WHERE schemaname = 'public' AND viewname NOT IN " + EF12_VIEWS + " AND viewname NOT IN " + EF13_VIEWS + " AND viewname NOT IN " + EF14_VIEWS + " AND viewname NOT IN " + V66_VIEWS + " AND viewname NOT LIKE 'v\\_card\\_%' AND viewname NOT LIKE '%\\_v2' ORDER BY 1";
    private static final String ROWS = "SELECT 'expenses', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM expenses t UNION ALL SELECT 'account_transfers', COUNT(*), COALESCE(md5(string_agg(to_jsonb(t)::text, '' ORDER BY id)), '') FROM account_transfers t "
            + "UNION ALL SELECT 'funds', COUNT(*), COALESCE(md5(string_agg(t.id::text || t.name, '' ORDER BY id)), '') FROM funds t ORDER BY 1";

    @Test
    void migratesFromV45AsAdditionAndIsRerunnable() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("45").load().migrate();
        assertThat(jdbc.queryForObject("SELECT to_regclass('card_terms') IS NULL", Boolean.class)).isTrue();

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig11@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig11','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long card = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Tarjeta','tarjeta','CREDIT_CARD') RETURNING id", Long.class, acc);
        jdbc.update("INSERT INTO funds (account_id, name, normalized_name, kind, scope, idempotency_key, request_hash) VALUES (?,'SOAT','soat','CONTINGENCY','FAMILY','fund-key-0001','h')", acc);
        String structure = jdbc.queryForList(STRUCTURE).toString();
        List<String> views = jdbc.queryForList(VIEWS_OLD, String.class);
        String rows = jdbc.queryForList(ROWS.replace("to_jsonb(t)::text", "(to_jsonb(t) - 'idempotency_key' - 'request_hash')::text")).toString();

        Flyway.configure().dataSource(ds).load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('46','47','48','49') AND success", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList(STRUCTURE).toString()).isEqualTo(structure);
        assertThat(jdbc.queryForList(VIEWS_OLD, String.class)).isEqualTo(views);                 // legacy views untouched (obsolete, kept for the previous image)
        assertThat(jdbc.queryForList(ROWS.replace("to_jsonb(t)::text", "(to_jsonb(t) - 'idempotency_key' - 'request_hash')::text")).toString()).isEqualTo(rows);
        for (String t : List.of("card_terms", "card_opening_composition", "card_statements", "card_movements", "card_statement_reconciliations")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + t, Integer.class)).isZero();   // no backfill
        }
        assertThat(jdbc.queryForObject("SELECT card_financial_account_id IS NULL FROM funds", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_card_liability_movements", Integer.class)).isZero();   // previous image keeps its view
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_card_liability_events_v2", Integer.class)).isZero();

        // guards
        jdbc.update("INSERT INTO card_terms (account_id, financial_account_id, effective_from, cut_rule, cut_day, due_rule, due_days, idempotency_key, request_hash) VALUES (?,?,'2026-01-01','FIXED_DAY',15,'DAYS_AFTER_CUT',20,'terms-key-0001','h')", acc, card);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO card_terms (account_id, financial_account_id, effective_from, cut_rule, cut_day, due_rule, due_days, idempotency_key, request_hash) VALUES (?,?,'2026-06-01','FIXED_DAY',20,'DAYS_AFTER_CUT',20,'terms-key-0002','h')", acc, card)).isInstanceOf(Exception.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE card_terms SET cut_day = 20")).hasMessageContaining("immutable");
        jdbc.update("INSERT INTO card_statements (account_id, financial_account_id, period_start, cut_date, statement_total, idempotency_key, request_hash) VALUES (?,?,'2026-11-01','2026-11-30',100,'stmt-key-0001','h')", acc, card);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO card_statements (account_id, financial_account_id, period_start, cut_date, statement_total, idempotency_key, request_hash) VALUES (?,?,'2026-11-15','2026-12-15',100,'stmt-key-0002','h')", acc, card)).isInstanceOf(Exception.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("DELETE FROM card_statements")).isInstanceOf(Exception.class);

        // re-runnable twice WITH rows present
        String cardRows = jdbc.queryForList("SELECT to_jsonb(t) FROM card_terms t").toString() + jdbc.queryForList("SELECT to_jsonb(t) FROM card_statements t").toString();
        for (String script : List.of("V46__card_terms_and_opening_composition.sql", "V47__card_statements.sql", "V48__card_movements_reconciliations_and_fund_card_links.sql", "V49__card_views.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration/" + script));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForList("SELECT to_jsonb(t) FROM card_terms t").toString() + jdbc.queryForList("SELECT to_jsonb(t) FROM card_statements t").toString()).isEqualTo(cardRows);
        assertThat(jdbc.queryForList(VIEWS_OLD, String.class)).isEqualTo(views);
        assertThat(Flyway.configure().dataSource(ds).load().migrate().migrationsExecuted).isZero();
    }
}
