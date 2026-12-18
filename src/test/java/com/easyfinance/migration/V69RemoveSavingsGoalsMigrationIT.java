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
 * V69 removes the savings-goals module (V57 objects only) from a V68 database with synthetic data: funds (with and without a goal), their movements, balances / liquidity / events views,
 * the project financing plan linked to a fund and the historical audit events stay exactly the same; only the goal-exclusive objects disappear. Safe to re-run.
 */
@Testcontainers
class V69RemoveSavingsGoalsMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String[] SNAPSHOTS = {
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM funds t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM fund_movements t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM fund_target_history t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY fund_id), '') FROM v_fund_balances t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY expense_id), '') FROM v_fund_expense_coverage t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY to_jsonb(t)::text), '') FROM v_liquidity_movements_v2 t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY to_jsonb(t)::text), '') FROM v_financial_events_v4 t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM project_financing_plans t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM audit_events t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM financial_accounts t",
            "SELECT COALESCE(string_agg(to_jsonb(t)::text, '|' ORDER BY id), '') FROM expenses t"
    };

    private static final String OBJECTS = "SELECT (to_regclass('fund_goal_profiles') IS NOT NULL)::text || (to_regclass('fund_goal_revisions') IS NOT NULL)::text || (to_regclass('v_savings_goal_status') IS NOT NULL)::text"
            + " || (to_regprocedure('fund_goal_revisions_immutable()') IS NOT NULL)::text";

    private List<String> snapshot(JdbcTemplate jdbc) {
        return java.util.Arrays.stream(SNAPSHOTS).map(q -> jdbc.queryForObject(q, String.class)).toList();
    }

    @Test
    void removesOnlyTheSavingsGoalObjectsAndKeepsEverythingElseIntact() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("68").load().migrate();
        assertThat(jdbc.queryForObject(OBJECTS, String.class)).isEqualTo("truetruetruetrue");

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig69@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig69','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_ADMIN", "ACTIVE");
        long held = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind) VALUES (?,'Ahorros','ahorros','BANK_ACCOUNT') RETURNING id", Long.class, acc);
        long withGoal = jdbc.queryForObject("INSERT INTO funds (account_id, name, normalized_name, kind, scope, target_amount, target_date, target_date_precision, held_financial_account_id, notes, idempotency_key, request_hash)"
                + " VALUES (?,'Emergencia','emergencia','CONTINGENCY','FAMILY',5000,'2027-06-30','EXACT',?,'Soporte emergencia','fund-key-0001','h') RETURNING id", Long.class, acc, held);
        long withoutGoal = jdbc.queryForObject("INSERT INTO funds (account_id, name, normalized_name, kind, scope, owner_participant_id, notes, idempotency_key, request_hash)"
                + " VALUES (?,'SOAT','soat','FUTURE_EXPENSE','INDIVIDUAL',?,'Nota del fondo','fund-key-0002','h') RETURNING id", Long.class, acc, part);
        jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, participant_id, idempotency_key, request_hash) VALUES (?,?,'OPENING_BALANCE',1000,'2026-01-01',?,'mov-key-0001','h')", acc, withGoal, part);
        jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, participant_id, idempotency_key, request_hash) VALUES (?,?,'CONTRIBUTION',300,'2026-02-01',?,'mov-key-0002','h')", acc, withGoal, part);
        jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, participant_id, idempotency_key, request_hash) VALUES (?,?,'CONTRIBUTION',200,'2026-02-01',?,'mov-key-0003','h')", acc, withoutGoal, part);
        long project = jdbc.queryForObject("INSERT INTO projects(account_id,name,state,scope,idempotency_key,request_hash) VALUES(?,?,?,?,?,?) RETURNING id", Long.class, acc, "Proyecto", "ACTIVE", "FAMILY", "proj-key-0001", "b".repeat(64));
        jdbc.update("INSERT INTO project_financing_plans(account_id,project_id,source_kind,fund_id,planned_amount,idempotency_key,request_hash) VALUES(?,?,'FUND',?,500,'plan-key-0001','h')", acc, project, withGoal);
        long goal = jdbc.queryForObject("INSERT INTO fund_goal_profiles(account_id,fund_id,purpose,priority,goal_state,idempotency_key,request_hash) VALUES(?,?,'Soporte emergencia','CRITICAL','ACTIVE','goal-key-0001','h') RETURNING id", Long.class, acc, withGoal);
        jdbc.update("INSERT INTO fund_goal_revisions(account_id,goal_id,change_type,new_purpose,previous_priority,new_priority,previous_state,new_state,idempotency_key,request_hash) VALUES(?,?,'INITIAL','Soporte emergencia','MEDIUM','CRITICAL','ACTIVE','ACTIVE','rev-key-0001','h')", acc, goal);
        jdbc.update("INSERT INTO audit_events(event_type, aggregate_type, aggregate_id, account_id) VALUES ('SAVINGS_GOAL_CREATED','SAVINGS_GOAL',?,?)", goal, acc);
        jdbc.update("INSERT INTO audit_events(event_type, aggregate_type, aggregate_id, account_id) VALUES ('FUND_CREATED','FUND',?,?)", withGoal, acc);
        List<String> before = snapshot(jdbc);
        assertThat(before.get(0)).contains("Soporte emergencia").contains("Nota del fondo");
        assertThat(before.get(3)).contains("1300");

        Flyway.configure().dataSource(ds).load().migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '69' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(OBJECTS, String.class)).isEqualTo("falsefalsefalsefalse");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_trigger WHERE tgname = 'trg_fund_goal_revisions_immutable'", Integer.class)).isZero();
        assertThat(snapshot(jdbc)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE event_type = 'SAVINGS_GOAL_CREATED'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM project_financing_plans WHERE fund_id = " + withGoal, Integer.class)).isEqualTo(1);

        // re-runnable and the funds keep working
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V69__remove_savings_goals.sql"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        assertThat(snapshot(jdbc)).isEqualTo(before);
        assertThat(Flyway.configure().dataSource(ds).load().migrate().migrationsExecuted).isZero();
    }
}
