package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.ExpenseSummaryQuery;
import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.CancelDebtPort;
import com.easyfinance.debts.application.port.in.CreateManualDebtPort;
import com.easyfinance.debts.application.port.in.GetDebtPort;
import com.easyfinance.debts.application.port.in.GetInterestProjectionPort;
import com.easyfinance.debts.application.port.in.ListCapitalMovementsPort;
import com.easyfinance.debts.application.port.in.ListDebtsPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.application.response.RegisterDebtPaymentResponse;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtInterestPeriod;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.AfterEach;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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

/** EF-05 integration support: one PostgreSQL container and Spring context shared by the interest-only ITs (synthetic data only). */
@SpringBootTest(classes = {EasyFinanceApplication.class, InterestOnlyITSupport.TestConfig.class})
@ActiveProfiles("test")
abstract class InterestOnlyITSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    static final LocalDate FROM = LocalDate.of(2024, 1, 1);
    static final LocalDate TO = LocalDate.of(2026, 12, 31);
    static final BigDecimal ONE_PERCENT = new BigDecimal("0.01");

    @Autowired CreateManualDebtPort createDebtPort;
    @Autowired GetDebtPort getDebtPort;
    @Autowired ListDebtsPort listDebtsPort;
    @Autowired CancelDebtPort cancelDebtPort;
    @Autowired RegisterDebtPaymentPort registerPaymentPort;
    @Autowired CancelDebtPaymentPort cancelPaymentPort;
    @Autowired RegisterCapitalMovementPort registerMovementPort;
    @Autowired ListCapitalMovementsPort listMovementsPort;
    @Autowired CancelCapitalMovementPort cancelMovementPort;
    @Autowired GetInterestProjectionPort projectionPort;
    @Autowired AnalyticsQueryPort analytics;
    @Autowired TestCurrentUserProvider currentUser;
    @Autowired FailingAuditPort auditPort;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @AfterEach
    void resetSupport() {
        auditPort.fail.set(false);
        currentUser.clear();
    }

    // ------------------------------------------------------------------------------------------ fixtures

    record Fx(long accountId, long partA, long partB, long userA, long catIncome, long catHouse, long catCar, long pmDebit, long otherAccountId, long otherPart) {
    }

    /** Account with participants A (acts as the user) and B, a second account with participant C, categories and a payment method. */
    Fx fixture() {
        long n = System.nanoTime();
        long userA = user("a", n);
        long partA = participant(userA, "P1");
        long userB = user("b", n);
        long partB = participant(userB, "P2");
        long userC = user("c", n);
        long partC = participant(userC, "C");
        long accountId = account("EF05 " + n, partA, partB);
        long otherAccountId = account("EF05 other " + n, partC);
        long catIncome = category(accountId, "Nomina" + n, "INCOME");
        long catHouse = category(accountId, "Casa" + n, "EXPENSE");
        long catCar = category(accountId, "Carro" + n, "EXPENSE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, "Debito" + n, "debito" + n, "DEBIT_CARD", "ACTIVE");
        // unrelated cash activity so that analytics are not all zeros
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                accountId, catIncome, partA, "Nómina", 10_000_000, "COP", LocalDate.of(2026, 5, 2), "ACTIVE");
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                accountId, catHouse, pm, partA, "Mercado", 500_000, "COP", LocalDate.of(2026, 5, 11), "PAID", "ACTIVE", "SIMPLE", "MANUAL");
        return new Fx(accountId, partA, partB, userA, catIncome, catHouse, catCar, pm, otherAccountId, partC);
    }

    private long user(String tag, long n) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef05" + tag + "-" + n + "@example.com", "hash", tag, "ACTIVE");
    }

    private long participant(long userId, String name) {
        return jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, userId, name, "ACTIVE");
    }

    private long account(String name, long... participants) {
        long id = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?,?) RETURNING id", Long.class, name, "ACTIVE");
        for (long p : participants) {
            jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", id, p, "ACCOUNT_MEMBER", "ACTIVE");
        }
        return id;
    }

    private long category(long accountId, String name, String type) {
        return jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, accountId, name, name.toLowerCase(), type, "ACTIVE");
    }

    void asAdmin(Fx fx, long participantId) {
        jdbc.update("UPDATE account_participants SET role = 'ACCOUNT_ADMIN' WHERE account_id = ? AND participant_id = ?", fx.accountId(), participantId);
    }

    // ------------------------------------------------------------------------------------------ operations

    static Money cop(String value) {
        return Money.cop(new BigDecimal(value));
    }

    DebtResponse createInterestOnly(Fx fx, String total, LocalDate startDate, CapitalMovementDatePrecision precision, LocalDate principalDate) {
        currentUser.set(fx.partA());
        return createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "Préstamo sintético", null, cop(total), null, null,
                startDate, null, null, null, DebtRepaymentMode.INTEREST_ONLY, ONE_PERCENT, null, null, principalDate, precision));
    }

    DebtResponse createInterestOnly(Fx fx, String total) {
        return createInterestOnly(fx, total, LocalDate.of(2024, 11, 23), null, null);
    }

    DebtResponse createScheduled(Fx fx, String total, Integer count, String installment) {
        currentUser.set(fx.partA());
        return createDebtPort.createManualDebt(new CreateManualDebtCommand(fx.accountId(), null, "Libranza sintética", null, cop(total), count,
                installment == null ? null : cop(installment), LocalDate.of(2026, 1, 1), null, null));
    }

    RegisterDebtPaymentResponse pay(Fx fx, long debtId, DebtPaymentType type, String capital, String interest, LocalDate date) {
        currentUser.set(fx.partA());
        return registerPaymentPort.registerDebtPayment(new RegisterDebtPaymentCommand(fx.accountId(), debtId, type, cop(capital), cop(interest), date, "Pago", false, null, null, null));
    }

    RegisterCapitalMovementResponse disburse(Fx fx, long debtId, String amount, LocalDate date, CapitalMovementDatePrecision precision) {
        currentUser.set(fx.partA());
        return registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), debtId,
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop(amount), date, precision, CapitalMovementCashEffect.NONE, null, uniqueKey()));
    }

    /** The idempotency key is mandatory: every test request gets its own unique one unless the test is about retries. */
    static String uniqueKey() {
        return "it-" + java.util.UUID.randomUUID();
    }

    /** Command with a fresh unique idempotency key (the key is required). */
    static RegisterCapitalMovementCommand keyed(Long accountId, Long debtId, CapitalMovementType type, Money amount, LocalDate date,
                                                CapitalMovementDatePrecision precision, CapitalMovementCashEffect cashEffect, String notes) {
        return new RegisterCapitalMovementCommand(accountId, debtId, type, amount, date, precision, cashEffect, notes, uniqueKey());
    }

    RegisterCapitalMovementResponse disburseKeyed(Fx fx, long debtId, String amount, String notes, String idempotencyKey) {
        currentUser.set(fx.partA());
        return registerMovementPort.registerCapitalMovement(new RegisterCapitalMovementCommand(fx.accountId(), debtId,
                CapitalMovementType.ADDITIONAL_DISBURSEMENT, cop(amount), null, CapitalMovementDatePrecision.UNKNOWN, CapitalMovementCashEffect.NONE, notes, idempotencyKey));
    }

    void cancelMovement(Fx fx, long debtId, long movementId) {
        currentUser.set(fx.partA());
        cancelMovementPort.cancelCapitalMovement(fx.accountId(), debtId, movementId);
    }

    void cancelDebt(Fx fx, long debtId) {
        currentUser.set(fx.partA());
        cancelDebtPort.cancelDebt(fx.accountId(), debtId);
    }

    /** The EF-05 invariants of an INTEREST_ONLY debt, read straight from SQL (independent of the application code). */
    void assertInvariants(long debtId) {
        var d = jdbc.queryForMap("SELECT total_amount, remaining_amount FROM debts WHERE id = ?", debtId);
        BigDecimal total = (BigDecimal) d.get("total_amount");
        BigDecimal remaining = (BigDecimal) d.get("remaining_amount");
        BigDecimal active = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM debt_capital_movements WHERE debt_id = ? AND status = 'ACTIVE'", BigDecimal.class, debtId);
        BigDecimal amortized = jdbc.queryForObject("SELECT COALESCE(SUM(capital_amount),0) FROM debt_payments WHERE debt_id = ? AND status = 'ACTIVE'", BigDecimal.class, debtId);
        assertThat(active).as("sum of ACTIVE movements = total_amount").isEqualByComparingTo(total);
        assertThat(total.subtract(amortized)).as("total - amortized capital = remaining_amount").isEqualByComparingTo(remaining);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ? AND movement_type = 'INITIAL_PRINCIPAL' AND status = 'ACTIVE'", Integer.class, debtId)).isEqualTo(1);
    }

    DebtResponse debt(Fx fx, long debtId) {
        currentUser.set(fx.partA());
        return getDebtPort.getDebt(fx.accountId(), debtId);
    }

    // ------------------------------------------------------------------------------------------ assertions and measures

    void assertCode(Callable<?> action, String code) {
        assertThatThrownBy(action::call).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    long count(String fromWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Long.class);
    }

    long auditCount(long accountId, String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = ?", Long.class, accountId, eventType);
    }

    String row(String table, long id) {
        return jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id).toString();
    }

    /** Everything that must not change when a debt or a capital movement is created: rows and cash/analytics figures. */
    record Snapshot(long expenses, long incomes, long budgetImpacts, String analyticsSignature) {
    }

    /** Analytics windows are limited to 24 months, so 2024, 2025 and 2026 are measured separately. */
    String analyticsSignature(long accountId) {
        StringBuilder signature = new StringBuilder();
        for (int year = 2024; year <= 2026; year++) {
            LocalDate from = LocalDate.of(year, 1, 1), to = LocalDate.of(year, 12, 31);
            var cash = analytics.getCashflowSummary(new CashflowSummaryQuery(accountId, from, to, null, null, null));
            var expenses = analytics.getExpenseSummary(new ExpenseSummaryQuery(accountId, from, to, null, null, null, null, null, null));
            String categories = analytics.getExpensesByCategory(new ExpenseBreakdownQuery(accountId, from, to, null, null, null, null, null, null)).toString();
            String series = analytics.getCashflow(accountId, from, to, CashflowGroupBy.MONTH, null).toString();
            signature.append(year).append('|').append(cash.totalIncome().toPlainString()).append('|').append(cash.totalSimpleExpenseOutflow().toPlainString())
                    .append('|').append(cash.totalDebtPaymentOutflow().toPlainString()).append('|').append(cash.totalOutflow().toPlainString())
                    .append('|').append(cash.netCashflow().toPlainString()).append('|').append(cash.reconciliation())
                    .append('|').append(expenses.totalExpensesConceptual().toPlainString()).append('|').append(categories).append('|').append(series).append('\n');
        }
        return signature.toString();
    }

    Snapshot snapshot(Fx fx) {
        String signature = analyticsSignature(fx.accountId());
        return new Snapshot(count("expenses WHERE account_id = " + fx.accountId()), count("incomes WHERE account_id = " + fx.accountId()),
                count("budget_impacts WHERE account_id = " + fx.accountId()), signature);
    }

    List<Object> race(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return task.call();
                    } catch (DomainException ex) {
                        return ex;
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    /** Runs every task on its own real thread released at the same instant; domain rejections are returned as results. */
    List<Object> raceAll(List<Callable<Object>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch ready = new CountDownLatch(tasks.size());
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        return task.call();
                    } catch (DomainException ex) {
                        return ex;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    @TestConfiguration
    static class TestConfig {
        /** Counts executed SQL statements (see {@link SqlStatementRecorder}); inactive unless a test starts recording. */
        @Bean
        static org.springframework.beans.factory.config.BeanPostProcessor sqlStatementCountingDataSourcePostProcessor() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof javax.sql.DataSource ds && "dataSource".equals(beanName) ? SqlStatementRecorder.wrap(ds) : bean;
                }
            };
        }

        @Bean
        @Primary
        TestCurrentUserProvider interestOnlyTestCurrentUserProvider(JdbcTemplate jdbc) {
            return new TestCurrentUserProvider(jdbc);
        }

        @Bean
        @Primary
        FailingAuditPort interestOnlyFailingAuditPort(@Qualifier("jdbcAuditEventAdapter") AuditEventPort delegate) {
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

        void clear() {
            participantId.set(null);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            Long pid = participantId.get();
            Long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, pid);
            return Optional.of(new CurrentUser(userId, pid, "ef05@example.com", Set.of("USER"), true));
        }
    }
}
