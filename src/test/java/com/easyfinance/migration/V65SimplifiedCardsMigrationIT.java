package com.easyfinance.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V65 is exercised against a V64 schema with an existing card configuration and payment-method link. */
@Testcontainers
class V65SimplifiedCardsMigrationIT {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void preservesExistingAmericanExpressConfigurationAndGuardsSameDayHistory() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(ds).target("64").load().migrate();

        long user = jdbc.queryForObject("INSERT INTO users(email,password_hash,full_name,status) VALUES('v65@example.com','h','Jonatan','ACTIVE') RETURNING id", Long.class);
        long participant = jdbc.queryForObject("INSERT INTO participants(user_id,display_name,status) VALUES(?,?,'ACTIVE') RETURNING id", Long.class, user, "Jonatan");
        long account = jdbc.queryForObject("INSERT INTO accounts(name,status) VALUES('V65','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants(account_id,participant_id,role,status) VALUES(?,?, 'ACCOUNT_ADMIN','ACTIVE')", account, participant);
        long pm = jdbc.queryForObject("INSERT INTO payment_methods(account_id,name,normalized_name,type,status) VALUES(?, 'American Express Platinum','american-express-platinum','CREDIT_CARD','ACTIVE') RETURNING id", Long.class, account);
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind,owner_participant_id,status) VALUES(?, 'American Express Platinum','american-express-platinum','CREDIT_CARD',?,'ACTIVE') RETURNING id", Long.class, account, participant);
        jdbc.update("INSERT INTO payment_method_account_links(account_id,payment_method_id,financial_account_id,effective_from,status) VALUES(?,?,?,'2025-01-01','ACTIVE')", account, pm, fa);
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?, '2025-01-01',10000000,'FIXED_DAY',15,'FIXED_DAY',2,'DECLARED','v65-existing-001','hash')", account, fa);

        Flyway.configure().dataSource(ds).load().migrate();
        assertThat(jdbc.queryForObject("SELECT payment_method_id FROM card_terms WHERE account_id=?", Long.class, account)).isEqualTo(pm);
        assertThat(jdbc.queryForObject("SELECT credit_limit FROM card_terms WHERE account_id=?", java.math.BigDecimal.class, account)).isEqualByComparingTo("10000000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_trigger WHERE tgrelid='card_terms'::regclass AND tgname IN ('trg_card_terms_no_overlap','trg_card_terms_immutable') AND NOT tgisinternal", Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update("UPDATE card_terms SET credit_limit=999 WHERE account_id=?", account)).hasMessageContaining("immutable");

        jdbc.update("UPDATE card_terms SET effective_to='2026-12-15',status='CANCELLED',closed_at=NOW() WHERE account_id=?", account);
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,payment_method_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?,?,'2026-12-15',12000000,'FIXED_DAY',15,'FIXED_DAY',2,'DECLARED','v65-same-day-b','hash-b')", account, fa, pm);
        jdbc.update("UPDATE card_terms SET effective_to='2026-12-15',status='CANCELLED',closed_at=NOW() WHERE account_id=? AND id=(SELECT MAX(id) FROM card_terms WHERE account_id=?)", account, account);
        jdbc.update("INSERT INTO card_terms(account_id,financial_account_id,payment_method_id,effective_from,credit_limit,cut_rule,cut_day,due_rule,due_day,source,idempotency_key,request_hash) VALUES(?,?,?,'2026-12-15',10000000,'FIXED_DAY',15,'FIXED_DAY',2,'DECLARED','v65-same-day-a','hash-a')", account, fa, pm);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM card_terms WHERE account_id=? AND effective_from='2026-12-15'", Integer.class, account)).isEqualTo(2);
        assertThat(Flyway.configure().dataSource(ds).load().migrate().migrationsExecuted).isZero();
    }
}
