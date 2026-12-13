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

/** EF-05: V27 -> V28 -> V29 with synthetic data: existing debts are untouched, constraints hold, an older application keeps working. */
@Testcontainers
class V28V29InterestOnlyMigrationIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String DEBT_INSERT = "INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state, repayment_mode, periodic_interest_rate, interest_period, installment_count, installment_amount, installment_currency) VALUES (?,?,'MANUAL',?,1000,1000,'COP',1000,'COP',?,'ACTIVE',?,?,?,?,?,?) RETURNING id";
    private static final String MOVEMENT_INSERT = "INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,?,?,?,?,?,?) RETURNING id";

    @Test
    void migratesExistingDebtsWithoutChangingThemAndEnforcesTheNewConstraints() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).target("27").load().migrate();
        assertThat(jdbc.queryForObject("SELECT MAX(version::int) FROM flyway_schema_history WHERE success", Integer.class)).isEqualTo(27);

        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES ('mig5@example.com','h','M','ACTIVE') RETURNING id", Long.class);
        long part = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, "M", "ACTIVE");
        long acc = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig','ACTIVE') RETURNING id", Long.class);
        long acc2 = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES ('Mig2','ACTIVE') RETURNING id", Long.class);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc, part, "ACCOUNT_MEMBER", "ACTIVE");
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", acc2, part, "ACCOUNT_MEMBER", "ACTIVE");
        long mortgage = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, installment_count, installment_amount, installment_currency, start_date, state) VALUES (?,?,'MANUAL','Hipoteca',1000,1200,'COP',900,'COP',12,100,'COP',?,'ACTIVE') RETURNING id",
                Long.class, acc, part, LocalDate.of(2026, 1, 1));
        long openManual = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,'MANUAL','Sin plazo',500,500,'COP',500,'COP',?,'ACTIVE') RETURNING id",
                Long.class, acc, part, LocalDate.of(2026, 2, 1));
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                acc, mortgage, part, "INSTALLMENT", 100, 80, 20, "COP", LocalDate.of(2026, 5, 1), "ACTIVE");
        String debtsBefore = jdbc.queryForList("SELECT id, account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, remaining_amount, installment_count, installment_amount, start_date, end_date, state FROM debts ORDER BY id").toString();
        String paymentsBefore = jdbc.queryForList("SELECT to_jsonb(p) - 'payment_method_id' - 'idempotency_key' - 'request_hash' FROM debt_payments p ORDER BY id").toString();

        Flyway.configure().dataSource(ds).load().migrate();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version IN ('28','29') AND success", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT id, account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, remaining_amount, installment_count, installment_amount, start_date, end_date, state FROM debts ORDER BY id").toString()).isEqualTo(debtsBefore);
        assertThat(jdbc.queryForList("SELECT to_jsonb(p) - 'payment_method_id' - 'idempotency_key' - 'request_hash' FROM debt_payments p ORDER BY id").toString()).isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debts WHERE repayment_mode = 'STANDARD' AND periodic_interest_rate IS NULL AND interest_period IS NULL AND originated_on IS NULL", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements", Integer.class)).isZero(); // no backfill

        // ---- V28 constraints
        LocalDate d = LocalDate.of(2026, 3, 1);
        long ok = jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "Interés", d, "INTEREST_ONLY", new BigDecimal("0.010000"), "MONTHLY", null, null, null);
        assertThat(jdbc.queryForObject("SELECT periodic_interest_rate FROM debts WHERE id = ?", BigDecimal.class, ok)).isEqualByComparingTo("0.01");
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "OTHER", null, null, null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "STANDARD", BigDecimal.ZERO, "MONTHLY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "STANDARD", new BigDecimal("1.000001"), "MONTHLY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "STANDARD", new BigDecimal("0.01"), "DAILY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "INTEREST_ONLY", null, "MONTHLY", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);      // no rate
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "INTEREST_ONLY", new BigDecimal("0.01"), null, null, null, null)).isInstanceOf(DataIntegrityViolationException.class); // no period
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "INTEREST_ONLY", new BigDecimal("0.01"), "MONTHLY", 12, null, null)).isInstanceOf(DataIntegrityViolationException.class);   // installments
        assertThatThrownBy(() -> jdbc.queryForObject(DEBT_INSERT, Long.class, acc, part, "X", d, "INTEREST_ONLY", new BigDecimal("0.01"), "MONTHLY", null, new BigDecimal("100"), "COP")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("UPDATE debts SET source_type = 'INSTALLMENT_EXPENSE' WHERE 1 = 0")).isZero();

        // ---- V29 constraints
        jdbc.update("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,'MANUAL','Otra cuenta',100,100,'COP',100,'COP',?,'ACTIVE')", acc2, part, d);
        long initial = jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "INITIAL_PRINCIPAL", 800, null, "UNKNOWN", "NONE", "ACTIVE");
        assertThat(jdbc.queryForObject("SELECT currency || '|' || date_precision || '|' || cash_effect FROM debt_capital_movements WHERE id = ?", String.class, initial)).isEqualTo("COP|UNKNOWN|NONE");
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "INITIAL_PRINCIPAL", 100, null, "UNKNOWN", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class); // second active initial
        long cancelledInitial = jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "INITIAL_PRINCIPAL", 100, null, "UNKNOWN", "NONE", "CANCELLED");
        assertThat(cancelledInitial).isPositive();                                                                                                                                      // cancelled ones do not count
        long extra = jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 200, LocalDate.of(2025, 12, 1), "APPROXIMATE", "NONE", "ACTIVE");
        jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 50, null, "UNKNOWN", "NONE", "ACTIVE");                                                  // many additional allowed
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "OTHER", 10, null, "UNKNOWN", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 0, null, "UNKNOWN", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", -5, null, "UNKNOWN", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, null, "FUZZY", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, null, "UNKNOWN", "WIRE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, null, "UNKNOWN", "NONE", "DELETED")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, null, "EXACT", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class);       // EXACT needs a date
        // EF-05 phase 1 -> EF-09 (V39): CASH_INFLOW is accepted only with exact date + payment method + participant; without them it violates the cash_ready CHECK in every shape
        for (Object[] args : new Object[][]{{null, "UNKNOWN"}, {d, "APPROXIMATE"}, {d, "EXACT"}}) {
            assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, args[0], args[1], "CASH_INFLOW", "ACTIVE"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("chk_debt_capital_movements_cash_ready");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_constraint WHERE conname = 'chk_debt_capital_movements_cash_inflow'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, ok, "ADDITIONAL_DISBURSEMENT", 10, d, "EXACT", "NONE", "ACTIVE")).isPositive(); // NONE is accepted
        long other = jdbc.queryForObject("SELECT id FROM debts WHERE account_id = ?", Long.class, acc2);
        assertThatThrownBy(() -> jdbc.queryForObject(MOVEMENT_INSERT, Long.class, acc, other, "ADDITIONAL_DISBURSEMENT", 10, null, "UNKNOWN", "NONE", "ACTIVE")).isInstanceOf(DataIntegrityViolationException.class); // cross-account FK
        assertThatThrownBy(() -> jdbc.update("DELETE FROM debts WHERE id = ?", ok)).isInstanceOf(DataIntegrityViolationException.class);                                                // RESTRICT
        assertThat(extra).isPositive();

        // ---- V29 idempotency key: nullable column (only the internally generated initial movement has none; the API requires it), 8-100 chars, unique per (account, debt) when present
        String keyedInsert = "INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, idempotency_key) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',10,?) RETURNING id";
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "key-00001")).isPositive();
        assertThatThrownBy(() -> jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "key-00001")).isInstanceOf(DataIntegrityViolationException.class); // duplicate key on the same debt
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "key-00002")).isPositive();
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, ok, null)).isPositive();                                                              // NULL keys never collide
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, ok, null)).isPositive();
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, mortgage, "key-00001")).isPositive();                                                 // same key on another debt is allowed
        assertThatThrownBy(() -> jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "short")).isInstanceOf(DataIntegrityViolationException.class);     // < 8 chars
        assertThatThrownBy(() -> jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "k".repeat(101))).isInstanceOf(DataIntegrityViolationException.class); // > 100 chars
        assertThat(jdbc.queryForObject(keyedInsert, Long.class, acc, ok, "k".repeat(100))).isPositive();

        // ---- an application from before V28/V29 never mentions the new columns/table: inserts and updates keep working
        long legacy = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,'MANUAL','Legado',700,700,'COP',700,'COP',?,'ACTIVE') RETURNING id",
                Long.class, acc, part, d);
        assertThat(jdbc.queryForObject("SELECT repayment_mode FROM debts WHERE id = ?", String.class, legacy)).isEqualTo("STANDARD");
        assertThat(jdbc.update("UPDATE debts SET remaining_amount = 600, updated_at = now() WHERE id = ?", legacy)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT repayment_mode FROM debts WHERE id = ?", String.class, mortgage)).isEqualTo("STANDARD");
        assertThat(openManual).isPositive();
    }
}
