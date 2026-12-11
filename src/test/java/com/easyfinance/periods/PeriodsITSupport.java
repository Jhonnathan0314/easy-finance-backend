package com.easyfinance.periods;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** EF-07 integration support: PostgreSQL 17 with ALL migrations, full context, business clock fixed (mutable) and a test current user. Synthetic data only. */
@SpringBootTest(classes = {EasyFinanceApplication.class, PeriodsITSupport.TestConfig.class})
@ActiveProfiles("test")
public abstract class PeriodsITSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected TestUser currentUser;
    @Autowired protected MutableClock clock;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @AfterEach
    void reset() {
        currentUser.participantId.set(null);
        clock.today.set(LocalDate.of(2026, 12, 10));
    }

    public record Fx(long accountId, long admin, long member, long outsider, long otherAccountId) {
    }

    protected Fx fixture() {
        long n = System.nanoTime();
        long admin = participant(n, "admin");
        long member = participant(n, "member");
        long outsider = participant(n, "outsider");
        long account = account("EF07 " + n, new long[]{admin, member}, new String[]{"ACCOUNT_ADMIN", "ACCOUNT_MEMBER"});
        long other = account("EF07 other " + n, new long[]{outsider}, new String[]{"ACCOUNT_ADMIN"});
        return new Fx(account, admin, member, outsider, other);
    }

    private long participant(long n, String tag) {
        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, "ef07" + tag + "-" + n + "@example.com", "hash", tag, "ACTIVE");
        return jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, tag, "ACTIVE");
    }

    private long account(String name, long[] participants, String[] roles) {
        long id = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?,?) RETURNING id", Long.class, name, "ACTIVE");
        for (int i = 0; i < participants.length; i++) {
            jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", id, participants[i], roles[i], "ACTIVE");
        }
        return id;
    }

    protected long category(long accountId, String type) {
        return jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                accountId, type + System.nanoTime(), type.toLowerCase() + System.nanoTime(), type, "ACTIVE");
    }

    protected long paymentMethod(long accountId) {
        return jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                accountId, "Cash" + System.nanoTime(), "cash" + System.nanoTime(), "CASH", "ACTIVE");
    }

    protected void income(long accountId, long categoryId, long participantId, int amount, String date) {
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                accountId, categoryId, participantId, "Income", amount, "COP", LocalDate.parse(date), "ACTIVE");
    }

    protected void expense(long accountId, long categoryId, long pm, long participantId, int amount, String date) {
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                accountId, categoryId, pm, participantId, "Expense", amount, "COP", LocalDate.parse(date), "PAID", "ACTIVE", "SIMPLE");
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }

        @Bean
        @Primary
        BusinessClock fixedBusinessClock(MutableClock clock) {
            return new BusinessClock(clock);
        }

        @Bean
        @Primary
        TestUser periodsTestUser(JdbcTemplate jdbc) {
            return new TestUser(jdbc);
        }
    }

    public static class MutableClock extends Clock {
        final AtomicReference<LocalDate> today = new AtomicReference<>(LocalDate.of(2026, 12, 10));

        @Override public ZoneId getZone() { return ZoneId.of("America/Bogota"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return today.get().atTime(12, 0).atZone(getZone()).toInstant(); }
    }

    public static class TestUser implements CurrentUserProvider {
        private final JdbcTemplate jdbc;
        final AtomicReference<Long> participantId = new AtomicReference<>();

        TestUser(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public void as(Long participantId) {
            this.participantId.set(participantId);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            Long pid = participantId.get();
            if (pid == null) {
                return Optional.empty();
            }
            Long userId = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, pid);
            return Optional.of(new CurrentUser(userId, pid, "ef07@example.com", Set.of("USER"), true));
        }
    }
}
