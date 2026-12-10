package com.easyfinance.receivables;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.DomainException;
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
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-06 integration support: PostgreSQL 17 container with ALL migrations (V1..V32) and the full Spring context. Synthetic data only. */
@SpringBootTest(classes = {EasyFinanceApplication.class, ReceivablesITSupport.TestConfig.class})
@ActiveProfiles("test")
public abstract class ReceivablesITSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired protected CounterpartiesPort counterparties;
    @Autowired protected ReceivablesPort receivables;
    @Autowired protected ReceivableMovementsPort movements;
    @Autowired protected ReceivableTermsPort terms;
    @Autowired protected ReceivableSummaryPort summaries;
    @Autowired protected TestCurrentUserProvider currentUser;
    @Autowired protected FailingAuditPort auditPort;
    @Autowired protected JdbcTemplate jdbc;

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

    public record Fx(long accountId, long partA, long partB, long pmDebit, long otherAccountId, long otherPart, long otherPm) {
    }

    protected Fx fixture() {
        long n = System.nanoTime();
        long partA = participant(user("a", n), "P1");
        long partB = participant(user("b", n), "P2");
        long partC = participant(user("c", n), "C");
        long accountId = account("EF06 " + n, partA, partB);
        long otherAccountId = account("EF06 other " + n, partC);
        return new Fx(accountId, partA, partB, paymentMethod(accountId, n), otherAccountId, partC, paymentMethod(otherAccountId, n + 1));
    }

    private long paymentMethod(long accountId, long n) {
        return jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                accountId, "Debito" + n, "debito" + n, "DEBIT_CARD", "ACTIVE");
    }

    private long user(String tag, long n) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef06" + tag + "-" + n + "@example.com", "hash", tag, "ACTIVE");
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

    // ------------------------------------------------------------------------------------------ operations

    protected static String key() {
        return "it-" + UUID.randomUUID();
    }

    protected static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    protected static LocalDate day(String iso) {
        return LocalDate.parse(iso);
    }

    protected long counterparty(Fx fx, String name) {
        currentUser.set(fx.partA());
        return counterparties.create(new CreateCounterparty(fx.accountId(), key(), name, CounterpartyRelationship.FAMILY, null)).counterparty().id();
    }

    protected static MovementSpec opening(String capital) {
        return new MovementSpec(MovementType.OPENING_BALANCE, d(capital), null, null, DatePrecision.UNKNOWN, null, null, null, null, null);
    }

    protected static MovementSpec openingDated(String capital, LocalDate date, DatePrecision precision) {
        return new MovementSpec(MovementType.OPENING_BALANCE, d(capital), null, date, precision, null, null, null, null, null);
    }

    protected static MovementSpec collection(String capital, String interest, LocalDate date, DatePrecision precision) {
        return new MovementSpec(MovementType.COLLECTION, d(capital), d(interest), date, precision, CashEffect.NONE, CashNoneReason.HISTORICAL_PRE_REGISTRATION,
                null, null, null);
    }

    protected static MovementSpec cashCollection(Fx fx, String capital, String interest, LocalDate date) {
        return new MovementSpec(MovementType.COLLECTION, d(capital), d(interest), date, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null);
    }

    protected static MovementSpec disbursement(String capital, LocalDate date, DatePrecision precision) {
        return new MovementSpec(MovementType.DISBURSEMENT, d(capital), null, date, precision, CashEffect.NONE, CashNoneReason.HISTORICAL_PRE_REGISTRATION, null, null, null);
    }

    protected ReceivableView createReceivable(Fx fx, long counterpartyId, String name, MovementSpec origin) {
        return createReceivable(fx, counterpartyId, name, origin, null);
    }

    protected ReceivableView createReceivable(Fx fx, long counterpartyId, String name, MovementSpec origin, TermsSpec terms) {
        currentUser.set(fx.partA());
        return receivables.create(new CreateReceivable(fx.accountId(), key(), counterpartyId, fx.partA(), name, null, null, null, PriorRecoveryEvidence.NONE,
                null, DatePrecision.UNKNOWN, origin, terms)).receivable();
    }

    protected MovementResult register(Fx fx, long receivableId, MovementSpec spec) {
        currentUser.set(fx.partA());
        return movements.register(new RegisterMovement(fx.accountId(), receivableId, key(), spec, null));
    }

    protected ReceivableView get(Fx fx, long receivableId) {
        currentUser.set(fx.partA());
        return receivables.get(fx.accountId(), receivableId);
    }

    protected void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }

    protected long count(String fromWhere) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Long.class);
    }

    protected long auditCount(long accountId, String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = ?", Long.class, accountId, eventType);
    }

    /** Aggregates stored on the receivable must equal what the ACTIVE movements say, read straight from SQL. */
    protected void assertInvariants(long receivableId) {
        var r = jdbc.queryForMap("SELECT * FROM receivables WHERE id = ?", receivableId);
        BigDecimal opening = sum("capital_amount", receivableId, "OPENING_BALANCE");
        BigDecimal disbursed = sum("capital_amount", receivableId, "DISBURSEMENT");
        BigDecimal recovered = sum("capital_amount", receivableId, "COLLECTION");
        BigDecimal interest = sum("interest_amount", receivableId, "COLLECTION");
        if ("CANCELLED".equals(r.get("state"))) {
            assertThat((BigDecimal) r.get("principal_outstanding")).isEqualByComparingTo("0");
            return;
        }
        assertThat((BigDecimal) r.get("opening_principal")).isEqualByComparingTo(opening);
        assertThat((BigDecimal) r.get("disbursed_principal_registered")).isEqualByComparingTo(disbursed);
        assertThat((BigDecimal) r.get("recovered_principal_registered")).isEqualByComparingTo(recovered);
        assertThat((BigDecimal) r.get("interest_collected_registered")).isEqualByComparingTo(interest);
        assertThat((BigDecimal) r.get("principal_outstanding")).isEqualByComparingTo(opening.add(disbursed).subtract(recovered));
    }

    private BigDecimal sum(String column, long receivableId, String type) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(" + column + "),0) FROM receivable_movements WHERE receivable_id = ? AND status = 'ACTIVE' AND movement_type = ?",
                BigDecimal.class, receivableId, type);
    }

    /** Runs every task on its own thread released at the same instant; domain rejections are returned as results. */
    protected List<Object> raceAll(List<Callable<Object>> tasks) throws Exception {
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
        TestCurrentUserProvider receivablesTestCurrentUserProvider(JdbcTemplate jdbc) {
            return new TestCurrentUserProvider(jdbc);
        }

        @Bean
        @Primary
        FailingAuditPort receivablesFailingAuditPort(@Qualifier("jdbcAuditEventAdapter") AuditEventPort delegate) {
            return new FailingAuditPort(delegate);
        }
    }

    public static class FailingAuditPort implements AuditEventPort {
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

    public static class TestCurrentUserProvider implements CurrentUserProvider {
        private final JdbcTemplate jdbc;
        private final AtomicReference<Long> participantId = new AtomicReference<>();

        TestCurrentUserProvider(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public void set(Long participantId) {
            this.participantId.set(participantId);
        }

        void clear() {
            participantId.set(null);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            Long pid = participantId.get();
            if (pid == null) {
                return Optional.empty();
            }
            Long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, pid);
            return Optional.of(new CurrentUser(userId, pid, "ef06@example.com", Set.of("USER"), true));
        }
    }
}
