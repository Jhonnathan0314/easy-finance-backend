package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand;
import com.easyfinance.debts.application.command.UpdateDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.ReclassifyDebtPaymentCashflowTreatmentPort;
import com.easyfinance.debts.application.port.in.UpdateDebtPaymentPort;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-02: explicit reclassification of a debt payment's cash-flow treatment, against a real PostgreSQL. */
@SpringBootTest(classes = {EasyFinanceApplication.class, DebtPaymentCashflowTreatmentIT.TestConfig.class})
@ActiveProfiles("test")
@Testcontainers
class DebtPaymentCashflowTreatmentIT {

    private static final LocalDate FROM = LocalDate.of(2026, 5, 1);
    private static final LocalDate TO = LocalDate.of(2026, 5, 31);

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired private ReclassifyDebtPaymentCashflowTreatmentPort reclassifyPort;
    @Autowired private UpdateDebtPaymentPort updatePort;
    @Autowired private CancelDebtPaymentPort cancelPort;
    @Autowired private AnalyticsQueryPort analytics;
    @Autowired private TestCurrentUserProvider currentUser;
    @Autowired private FailingAuditPort auditPort;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @AfterEach
    void reset() {
        auditPort.fail.set(false);
        currentUser.clear();
    }

    // ---- 1, 2, 3, 4, 5, 14 ----------------------------------------------------------------------------------------

    @Test
    void reclassifiesBothWaysChangingOnlyTheTreatmentAndWritingTheAuditEvent() {
        Fx fx = fixture("ACTIVE", true);
        currentUser.set(fx.participantId());
        String paymentBefore = paymentSnapshot(fx.paymentId());
        String debtBefore = debtSnapshot(fx.debtId());
        String impactsBefore = impactsSnapshot(fx.accountId());

        var toWithheld = reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "  Pago descontado directamente de nómina  "));

        assertThat(toWithheld.cashflowTreatment()).isEqualTo("ALREADY_WITHHELD");
        assertThat(treatment(fx.paymentId())).isEqualTo("ALREADY_WITHHELD");
        assertThat(paymentSnapshot(fx.paymentId())).isEqualTo(paymentBefore);
        assertThat(debtSnapshot(fx.debtId())).isEqualTo(debtBefore);
        assertThat(impactsSnapshot(fx.accountId())).isEqualTo(impactsBefore);
        assertThat(count("expenses WHERE account_id = " + fx.accountId() + " AND source_type = 'DEBT_PAYMENT'")).isZero();

        Map<String, Object> event = jdbc.queryForMap("SELECT * FROM audit_events WHERE aggregate_id = ? ORDER BY id DESC LIMIT 1", fx.paymentId());
        assertThat(event.get("event_type")).isEqualTo("DEBT_PAYMENT_CASHFLOW_TREATMENT_CHANGED");
        assertThat(event.get("aggregate_type")).isEqualTo("DEBT_PAYMENT");
        assertThat(((Number) event.get("account_id")).longValue()).isEqualTo(fx.accountId());
        assertThat(((Number) event.get("actor_participant_id")).longValue()).isEqualTo(fx.participantId());
        assertThat(((Number) event.get("actor_user_id")).longValue()).isEqualTo(fx.userId());
        assertThat(event.get("occurred_at")).isNotNull();
        assertThat(event.get("previous_state_json").toString()).contains("CASH_OUTFLOW");
        assertThat(event.get("new_state_json").toString()).contains("ALREADY_WITHHELD");
        String metadata = event.get("metadata_json").toString();
        assertThat(metadata).contains("Pago descontado directamente de nómina").contains("\"debtId\"").doesNotContain("  Pago");
        assertThat(metadata.toLowerCase()).doesNotContain("token").doesNotContain("password");

        var back = reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.CASH_OUTFLOW, "Corrección: sí era un egreso"));
        assertThat(back.cashflowTreatment()).isEqualTo("CASH_OUTFLOW");
        assertThat(paymentSnapshot(fx.paymentId())).isEqualTo(paymentBefore);
        assertThat(debtSnapshot(fx.debtId())).isEqualTo(debtBefore);
        assertThat(impactsSnapshot(fx.accountId())).isEqualTo(impactsBefore);
        assertThat(auditCount(fx.paymentId())).isEqualTo(2);
    }

    // ---- 13 --------------------------------------------------------------------------------------------------------

    @Test
    void repeatedRequestIsSuccessfulWithoutChangesOrDuplicateAudit() {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());

        reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Descuento de nómina"));
        Object updatedAt = jdbc.queryForObject("SELECT updated_at FROM debt_payments WHERE id = ?", Object.class, fx.paymentId());
        var again = reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Descuento de nómina"));
        Fx fresh = fixture("ACTIVE", false);
        currentUser.set(fresh.participantId());
        var sameAsDefault = reclassifyPort.reclassifyCashflowTreatment(cmd(fresh, DebtPaymentCashflowTreatment.CASH_OUTFLOW, "Sin cambios aquí"));
        currentUser.set(fx.participantId());

        assertThat(again.cashflowTreatment()).isEqualTo("ALREADY_WITHHELD");
        assertThat(sameAsDefault.cashflowTreatment()).isEqualTo("CASH_OUTFLOW");
        assertThat(jdbc.queryForObject("SELECT updated_at FROM debt_payments WHERE id = ?", Object.class, fx.paymentId())).isEqualTo(updatedAt);
        assertThat(auditCount(fx.paymentId())).isEqualTo(1);
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(1);
        assertThat(auditCountForAccount(fresh.accountId())).isZero();
    }

    // ---- 6, 7, 8, 9 ------------------------------------------------------------------------------------------------

    @Test
    void rejectsAlreadyWithheldWhenAnActiveAssociatedExpenseExistsButAllowsTheOtherDirection() {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());
        long expenseId = insertLinkedExpense(fx, "ACTIVE");

        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Intento con gasto activo")))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class,
                        ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED"));
        assertThat(treatment(fx.paymentId())).isEqualTo("CASH_OUTFLOW");
        assertThat(auditCount(fx.paymentId())).isZero();

        // A cancelled associated expense does not block it.
        jdbc.update("UPDATE expenses SET status = 'CANCELLED' WHERE id = ?", expenseId);
        assertThat(reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Gasto ya cancelado")).cashflowTreatment())
                .isEqualTo("ALREADY_WITHHELD");
    }

    @Test
    void allowsClassifyingPaymentsOfPaidDebtsAndRejectsCancelledPaymentsAndCancelledDebts() {
        Fx paid = fixture("PAID", false);
        currentUser.set(paid.participantId());
        assertThat(reclassifyPort.reclassifyCashflowTreatment(cmd(paid, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Libranza liquidada")).cashflowTreatment())
                .isEqualTo("ALREADY_WITHHELD");
        assertThat(jdbc.queryForObject("SELECT state FROM debts WHERE id = ?", String.class, paid.debtId())).isEqualTo("PAID");

        Fx cancelledPayment = fixture("ACTIVE", false);
        currentUser.set(cancelledPayment.participantId());
        jdbc.update("UPDATE debt_payments SET status = 'CANCELLED' WHERE id = ?", cancelledPayment.paymentId());
        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(cancelledPayment, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Pago cancelado")))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_NOT_ACTIVE"));

        Fx cancelledDebt = fixture("CANCELLED", false);
        currentUser.set(cancelledDebt.participantId());
        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(cancelledDebt, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Deuda cancelada")))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_CANCELLED"));
        assertThat(auditCount(paid.paymentId())).isEqualTo(1);
        assertThat(auditCount(cancelledPayment.paymentId()) + auditCount(cancelledDebt.paymentId())).isZero();
    }

    // ---- 10, 11, 12 ------------------------------------------------------------------------------------------------

    @Test
    void rejectsNonMembersAndPaymentsOfOtherAccountsOrDebts() {
        Fx fx = fixture("ACTIVE", false);
        Fx other = fixture("ACTIVE", false);

        currentUser.set(other.participantId());
        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Sin permisos")))
                .isInstanceOf(NotFoundException.class); // non-members get the same "account not found" as every other operation

        currentUser.set(fx.participantId());
        // payment of another account / of another debt, addressed through this account and debt
        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(new ReclassifyDebtPaymentCashflowTreatmentCommand(
                fx.accountId(), fx.debtId(), other.paymentId(), DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Otro pago")))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_NOT_FOUND"));
        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(new ReclassifyDebtPaymentCashflowTreatmentCommand(
                fx.accountId(), other.debtId(), fx.paymentId(), DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Otra deuda")))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_NOT_FOUND"));

        assertThat(treatment(fx.paymentId())).isEqualTo("CASH_OUTFLOW");
        assertThat(treatment(other.paymentId())).isEqualTo("CASH_OUTFLOW");
        assertThat(auditCountForAccount(fx.accountId()) + auditCountForAccount(other.accountId())).isZero();
    }

    @Test
    void validatesTheReasonAfterTrimming() {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());
        for (String bad : new String[]{null, "", "     ", "  abc  ", "x".repeat(501), " ".repeat(10) + "abcd" + " ".repeat(10)}) {
            assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, bad)))
                    .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_PAYMENT_CASHFLOW_REASON_INVALID"));
        }
        assertThat(reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "  " + "y".repeat(500) + "  ")).cashflowTreatment())
                .isEqualTo("ALREADY_WITHHELD");
        assertThat(auditCountForAccount(fx.accountId())).isEqualTo(1);
    }

    // ---- 15 --------------------------------------------------------------------------------------------------------

    @Test
    void auditWriteFailureRollsBackTheReclassification() {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());
        auditPort.fail.set(true);

        assertThatThrownBy(() -> reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Fallará la auditoría")))
                .isInstanceOf(IllegalStateException.class).hasMessage("Forced audit failure.");

        assertThat(treatment(fx.paymentId())).isEqualTo("CASH_OUTFLOW");
        assertThat(auditCountForAccount(fx.accountId())).isZero();
    }

    // ---- 16 --------------------------------------------------------------------------------------------------------

    @Test
    void concurrentReclassificationsAreSerializedAndTheAuditTrailStaysConsistent() throws Exception {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch ready = new CountDownLatch(4);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                DebtPaymentCashflowTreatment target = i % 2 == 0 ? DebtPaymentCashflowTreatment.ALREADY_WITHHELD : DebtPaymentCashflowTreatment.CASH_OUTFLOW;
                Callable<Boolean> task = () -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    currentUser.setForThread(fx.participantId());
                    reclassifyPort.reclassifyCashflowTreatment(cmd(fx, target, "Cambio concurrente"));
                    return true;
                };
                futures.add(executor.submit(task));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Boolean> f : futures) {
                assertThat(f.get(30, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            executor.shutdownNow();
        }

        List<Map<String, Object>> events = jdbc.queryForList("SELECT previous_state_json::text AS p, new_state_json::text AS n FROM audit_events WHERE aggregate_id = ? ORDER BY id", fx.paymentId());
        String expectedPrevious = "CASH_OUTFLOW";
        for (Map<String, Object> e : events) {
            assertThat(e.get("p").toString()).contains(expectedPrevious);
            assertThat(e.get("n").toString()).doesNotContain(expectedPrevious);
            expectedPrevious = e.get("n").toString().contains("ALREADY_WITHHELD") ? "ALREADY_WITHHELD" : "CASH_OUTFLOW";
        }
        assertThat(events).isNotEmpty();
        assertThat(treatment(fx.paymentId())).isEqualTo(expectedPrevious);
    }

    // ---- 17 --------------------------------------------------------------------------------------------------------

    @Test
    void cashAnalyticsReflectTheChangeWhileDebtAndBudgetIndicatorsDoNot() {
        Fx fx = fixture("ACTIVE", true);
        currentUser.set(fx.participantId());
        long income = insertIncome(fx, 6_000_000);
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), fx.expenseCategoryId(), fx.paymentMethodId(), fx.participantId(), "Mercado", 500_000, "COP", LocalDate.of(2026, 5, 11), "PAID", "ACTIVE", "SIMPLE");
        jdbc.update("UPDATE debt_payments SET amount = 1200000, capital_amount = 1000000, interest_amount = 200000, payment_date = ? WHERE id = ?", LocalDate.of(2026, 5, 12), fx.paymentId());
        assertThat(income).isPositive();

        var before = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), FROM, TO, null, null, null));
        var monthlyBefore = analytics.getMonthlySummary(fx.accountId(), 2026, 5, FROM, TO);
        var debtBefore = analytics.getDebtSummary(fx.accountId());
        assertThat(before.netCashflow()).isEqualByComparingTo("4300000");

        reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Descuento por nómina"));

        var after = analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), FROM, TO, null, null, null));
        var monthlyAfter = analytics.getMonthlySummary(fx.accountId(), 2026, 5, FROM, TO);
        var byMonth = analytics.getCashflow(fx.accountId(), FROM, TO, CashflowGroupBy.MONTH, null);
        var byDay = analytics.getCashflow(fx.accountId(), FROM, TO, CashflowGroupBy.DAY, null);
        assertThat(after.netCashflow()).isEqualByComparingTo("5500000");
        assertThat(after.totalDebtPaymentOutflow()).isEqualByComparingTo("0");
        assertThat(after.totalDebtPaymentAlreadyWithheld()).isEqualByComparingTo("1200000");
        assertThat(monthlyAfter.netCashBalance()).isEqualByComparingTo("5500000");
        assertThat(byMonth).singleElement().satisfies(i -> assertThat(i.netCashflow()).isEqualByComparingTo("5500000"));
        assertThat(byDay.stream().map(i -> i.netCashflow()).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo("5500000");
        // unchanged indicators
        assertThat(monthlyAfter.totalDebtPaidInMonth()).isEqualByComparingTo(monthlyBefore.totalDebtPaidInMonth());
        assertThat(monthlyAfter.totalDebtRemaining()).isEqualByComparingTo(monthlyBefore.totalDebtRemaining());
        assertThat(monthlyAfter.netBalance()).isEqualByComparingTo(monthlyBefore.netBalance());
        assertThat(monthlyAfter.budgetPaid()).isEqualByComparingTo(monthlyBefore.budgetPaid());
        assertThat(analytics.getDebtSummary(fx.accountId()).totalPaidAmount()).isEqualByComparingTo(debtBefore.totalPaidAmount());

        reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.CASH_OUTFLOW, "Revertir clasificación"));
        assertThat(analytics.getCashflowSummary(new CashflowSummaryQuery(fx.accountId(), FROM, TO, null, null, null)).netCashflow()).isEqualByComparingTo("4300000");
    }

    // ---- 19 --------------------------------------------------------------------------------------------------------

    @Test
    void existingUpdateAndCancelStillWorkAndKeepTheReclassifiedTreatment() {
        Fx fx = fixture("ACTIVE", false);
        currentUser.set(fx.participantId());
        reclassifyPort.reclassifyCashflowTreatment(cmd(fx, DebtPaymentCashflowTreatment.ALREADY_WITHHELD, "Descuento por nómina"));

        var updated = updatePort.updateDebtPayment(new UpdateDebtPaymentCommand(fx.accountId(), fx.debtId(), fx.paymentId(), DebtPaymentType.INSTALLMENT,
                Money.cop(new BigDecimal("30.00")), Money.cop(new BigDecimal("5.00")), LocalDate.of(2026, 5, 20), "Editado"));
        assertThat(updated.payment().cashflowTreatment()).isEqualTo("ALREADY_WITHHELD");
        assertThat(treatment(fx.paymentId())).isEqualTo("ALREADY_WITHHELD");
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, fx.debtId())).isEqualByComparingTo("970.00");

        cancelPort.cancelDebtPayment(fx.accountId(), fx.debtId(), fx.paymentId());
        assertThat(jdbc.queryForObject("SELECT status FROM debt_payments WHERE id = ?", String.class, fx.paymentId())).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", BigDecimal.class, fx.debtId())).isEqualByComparingTo("1000.00");
        assertThat(auditCount(fx.paymentId())).isEqualTo(1);
    }

    // ---- fixtures / helpers ----------------------------------------------------------------------------------------

    private static ReclassifyDebtPaymentCashflowTreatmentCommand cmd(Fx fx, DebtPaymentCashflowTreatment t, String reason) {
        return new ReclassifyDebtPaymentCashflowTreatmentCommand(fx.accountId(), fx.debtId(), fx.paymentId(), t, reason);
    }

    private Fx fixture(String debtState, boolean withBudget) {
        long n = System.nanoTime();
        long userId = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef02-" + n + "@example.com", "hash", "U", "ACTIVE");
        long participantId = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, userId, "P", "ACTIVE");
        long accountId = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?,?) RETURNING id", Long.class, "EF02 " + n, "ACTIVE");
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", accountId, participantId, "ACCOUNT_MEMBER", "ACTIVE");
        long expenseCat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "E" + n, "e" + n, "EXPENSE", "ACTIVE");
        long incomeCat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "I" + n, "i" + n, "INCOME", "ACTIVE");
        long method = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "M" + n, "m" + n, "CASH", "ACTIVE");
        BigDecimal remaining = "PAID".equals(debtState) ? BigDecimal.ZERO : new BigDecimal("900.00");
        Long debtId;
        if (withBudget) {
            long originExpense = jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, expenseCat, method, participantId, "Laptop", 1000, "COP", LocalDate.of(2026, 5, 1), "PENDING", "ACTIVE", "INSTALLMENT");
            debtId = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, origin_expense_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, installment_count, installment_amount, installment_currency, start_date, end_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, participantId, originExpense, "INSTALLMENT_EXPENSE", "Laptop", 1000, 1000, "COP", 900, "COP", 2, 500, "COP", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 7, 1), debtState);
            long budget = jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, status) VALUES (?,?,?,?) RETURNING id", Long.class, accountId, 2026, 5, "ACTIVE");
            long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, debt_id, name, planned_amount, planned_currency, spent_amount, spent_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, budget, debtId, "Debt derived", 500, "COP", 0, "COP", "ACTIVE", "DEBT_DERIVED");
            jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, expected_currency, paid_amount, paid_currency, status, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    accountId, budget, sub, debtId, 2026, 5, 500, "COP", 100, "COP", "ACTIVE", "DEBT_INSTALLMENT");
        } else {
            debtId = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount, total_currency, remaining_amount, remaining_currency, start_date, state) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, participantId, "MANUAL", "Libranza " + n, 1000, 1000, "COP", remaining, "COP", LocalDate.of(2026, 5, 1), debtState);
        }
        long paymentId = jdbc.queryForObject("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, notes, status) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, accountId, debtId, participantId, "INSTALLMENT", 100, 100, 0, "COP", LocalDate.of(2026, 5, 11), "Cuota", "ACTIVE");
        return new Fx(accountId, debtId, paymentId, participantId, userId, expenseCat, incomeCat, method);
    }

    private long insertIncome(Fx fx, int amount) {
        return jdbc.queryForObject("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.incomeCategoryId(), fx.participantId(), "Nómina", amount, "COP", LocalDate.of(2026, 5, 10), "ACTIVE");
    }

    private long insertLinkedExpense(Fx fx, String status) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), fx.expenseCategoryId(), fx.paymentMethodId(), fx.participantId(), "Pago deuda", 100, "COP", LocalDate.of(2026, 5, 11), "PAID", status, "SIMPLE", "DEBT_PAYMENT", fx.paymentId());
    }

    private String treatment(long paymentId) {
        return jdbc.queryForObject("SELECT cashflow_treatment FROM debt_payments WHERE id = ?", String.class, paymentId);
    }

    private long count(String fromWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Long.class);
    }

    private long auditCountForAccount(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Long.class, accountId);
    }

    private long auditCount(long paymentId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE aggregate_id = ? AND aggregate_type = 'DEBT_PAYMENT'", Long.class, paymentId);
    }

    /** Every column except the treatment and the audit timestamps. */
    private String paymentSnapshot(long id) {
        return jdbc.queryForMap("SELECT id, account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, currency, payment_date, notes, status, created_at FROM debt_payments WHERE id = ?", id).toString();
    }

    private String debtSnapshot(long id) {
        return jdbc.queryForMap("SELECT remaining_amount, total_amount, state, updated_at FROM debts WHERE id = ?", id).toString();
    }

    private String impactsSnapshot(long accountId) {
        return jdbc.queryForList("SELECT id, expected_amount, paid_amount, status, updated_at FROM budget_impacts WHERE account_id = ? ORDER BY id", accountId).toString()
                + jdbc.queryForList("SELECT id, spent_amount, planned_amount, status, updated_at FROM sub_budgets WHERE account_id = ? ORDER BY id", accountId);
    }

    record Fx(long accountId, long debtId, long paymentId, long participantId, long userId, long expenseCategoryId, long incomeCategoryId, long paymentMethodId) {
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        TestCurrentUserProvider testCurrentUserProvider(JdbcTemplate jdbc) {
            return new TestCurrentUserProvider(jdbc);
        }

        @Bean
        @Primary
        FailingAuditPort failingAuditPort(@Qualifier("jdbcAuditEventAdapter") AuditEventPort delegate) {
            return new FailingAuditPort(delegate);
        }
    }

    static class FailingAuditPort implements AuditEventPort {
        private final AuditEventPort delegate;
        final AtomicBoolean fail = new AtomicBoolean();

        FailingAuditPort(AuditEventPort delegate) {
            this.delegate = delegate;
        }

        @Override
        public void record(AuditEvent event) {
            delegate.record(event);
            if (fail.get()) {
                throw new IllegalStateException("Forced audit failure.");
            }
        }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final JdbcTemplate jdbc;
        private final AtomicReference<Long> participantId = new AtomicReference<>();

        TestCurrentUserProvider(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        void set(Long participantId) {
            this.participantId.set(participantId);
        }

        void setForThread(Long participantId) {
            set(participantId);
        }

        void clear() {
            participantId.set(null);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            Long pid = participantId.get();
            Long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, pid);
            return Optional.of(new CurrentUser(userId, pid, "ef02@example.com", Set.of("USER"), true));
        }
    }
}
