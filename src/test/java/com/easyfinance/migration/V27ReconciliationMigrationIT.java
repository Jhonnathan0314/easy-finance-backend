package com.easyfinance.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-03: V26 -> V27 with synthetic data, constraints, and compatibility of a pre-V27 application with the new schema. */
@Testcontainers
class V27ReconciliationMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void migratesV26DataWithoutChangingItAndEnforcesTheNewConstraints() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("26").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(26);

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig','ACTIVE') RETURNING id", Long.class);
        long acc2 = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig2','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_MEMBER", "ACTIVE");
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc2, part, "ACCOUNT_MEMBER", "ACTIVE");
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "C", "c", "EXPENSE", "ACTIVE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc, "P", "p", "CASH", "ACTIVE");
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, acc, part, "MANUAL", "Hipoteca", 1000, 1000, "COP", 900, "COP", LocalDate.of(2026, 1, 1), "ACTIVE");
        long payment = jdbc.queryForObject("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, acc, debt, part, "INSTALLMENT", 100, 80, 20, "COP", LocalDate.of(2026, 5, 1), "ACTIVE");
        String insert = "INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id";
        long e1 = jdbc.queryForObject(insert, Long.class, acc, cat, pm, part, "Historico", 100, "COP", LocalDate.of(2026, 5, 1), "PAID", "ACTIVE", "SIMPLE", "MANUAL");
        long e2 = jdbc.queryForObject(insert, Long.class, acc, cat, pm, part, "Pendiente", 50, "COP", LocalDate.of(2026, 5, 2), "PENDING", "ACTIVE", "SIMPLE", "MANUAL");
        String before = jdbc.queryForList("SELECT id, account_id, amount, expense_date, payment_state, status, description FROM expenses ORDER BY id").toString();
        String paymentsBefore = jdbc.queryForList("SELECT to_jsonb(p) - 'payment_method_id' - 'idempotency_key' - 'request_hash' FROM debt_payments p ORDER BY id").toString();

        Flyway.configure().dataSource(ds).load().migrate();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '27' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT id, account_id, amount, expense_date, payment_state, status, description FROM expenses ORDER BY id").toString()).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT to_jsonb(p) - 'payment_method_id' - 'idempotency_key' - 'request_hash' FROM debt_payments p ORDER BY id").toString()).isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE reconciled_debt_payment_id IS NOT NULL OR reconciliation_difference_treatment IS NOT NULL OR reconciled_at IS NOT NULL OR reconciled_by IS NOT NULL", Integer.class)).isZero();

        String link = "UPDATE expenses SET reconciled_debt_payment_id = ?, reconciliation_difference_treatment = ?, reconciled_at = now(), reconciled_by = ? WHERE id = ?";
        assertThatThrownBy(() -> jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = ? WHERE id = ?", payment, e1)).isInstanceOf(DataIntegrityViolationException.class); // partial columns
        assertThatThrownBy(() -> jdbc.update(link, payment, "OTHER", user, e1)).isInstanceOf(DataIntegrityViolationException.class);                    // invalid treatment
        assertThatThrownBy(() -> jdbc.update(link, payment, "PAYMENT_ONLY", 999999L, e1)).isInstanceOf(DataIntegrityViolationException.class);         // unknown actor
        assertThatThrownBy(() -> jdbc.update(link, payment, "PAYMENT_ONLY", user, e2)).isInstanceOf(DataIntegrityViolationException.class);            // not PAID
        long otherAccExpense = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc2, "C", "c", "EXPENSE", "ACTIVE");
        long pm2 = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, acc2, "P", "p", "CASH", "ACTIVE");
        long foreign = jdbc.queryForObject(insert, Long.class, acc2, otherAccExpense, pm2, part, "Otra cuenta", 100, "COP", LocalDate.of(2026, 5, 1), "PAID", "ACTIVE", "SIMPLE", "MANUAL");
        assertThatThrownBy(() -> jdbc.update(link, payment, "PAYMENT_ONLY", user, foreign)).isInstanceOf(DataIntegrityViolationException.class);       // cross-account

        assertThat(jdbc.update(link, payment, "PAYMENT_ONLY", user, e1)).isEqualTo(1);
        long e3 = jdbc.queryForObject(insert, Long.class, acc, cat, pm, part, "Segundo", 100, "COP", LocalDate.of(2026, 5, 1), "PAID", "ACTIVE", "SIMPLE", "IMPORT");
        assertThatThrownBy(() -> jdbc.update(link, payment, "PAYMENT_ONLY", user, e3)).isInstanceOf(DataIntegrityViolationException.class);            // 1:1
        assertThatThrownBy(() -> jdbc.update("DELETE FROM debt_payments WHERE id = ?", payment)).isInstanceOf(DataIntegrityViolationException.class);   // RESTRICT
        assertThatThrownBy(() -> jdbc.update("UPDATE expenses SET status = 'CANCELLED' WHERE id = ?", e1)).isInstanceOf(DataIntegrityViolationException.class); // eligibility from own row

        // A pre-V27 application never mentions the new columns: inserts and updates keep working, and rows stay unreconciled.
        long legacy = jdbc.queryForObject(insert, Long.class, acc, cat, pm, part, "Escrito por la versión anterior", 77, "COP", LocalDate.of(2026, 5, 3), "PENDING", "ACTIVE", "SIMPLE", "MANUAL");
        assertThat(jdbc.update("UPDATE expenses SET amount = ?, payment_state = 'PAID', description = 'Editado' WHERE id = ?", new BigDecimal("78"), legacy)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reconciled_debt_payment_id FROM expenses WHERE id = ?", Long.class, legacy)).isNull();
        assertThat(jdbc.update("UPDATE debt_payments SET notes = 'nota' WHERE id = ?", payment)).isEqualTo(1);
        // Unlinking restores the original state exactly.
        jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = NULL, reconciliation_difference_treatment = NULL, reconciled_at = NULL, reconciled_by = NULL WHERE id = ?", e1);
        assertThat(jdbc.queryForObject("SELECT reconciled_debt_payment_id FROM expenses WHERE id = ?", Long.class, e1)).isNull();
    }
}
