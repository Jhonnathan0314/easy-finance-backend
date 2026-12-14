package com.easyfinance.budgets.infrastructure.persistence;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.budgets.application.command.CreateSubBudgetCommand;
import com.easyfinance.budgets.application.usecase.BudgetManagementUseCase;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.Money;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = EasyFinanceApplication.class)
@ActiveProfiles("test")
@Testcontainers
@Import(SubBudgetScopeConcurrencyIT.TestConfig.class)
class SubBudgetScopeConcurrencyIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired BudgetManagementUseCase budgetManagement;
    @Autowired TestCurrentUserProvider currentUser;

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Test
    void concurrentOverlappingScopesCommitOnlyOneLine() throws Exception {
        Fixture fixture = fixture();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch ready = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            currentUser.setParticipantId(fixture.participantId());
            Future<Boolean> root = pool.submit(() -> createIfAvailable(ready, fixture, fixture.rootCategoryId(), CategoryBudgetScope.DESCENDANTS));
            Future<Boolean> child = pool.submit(() -> createIfAvailable(ready, fixture, fixture.childCategoryId(), CategoryBudgetScope.EXACT));

            List<Boolean> committed = List.of(root.get(), child.get());
            assertThat(committed).containsExactlyInAnyOrder(true, false);
            assertThat(jdbc.queryForObject("select count(*) from sub_budgets where account_id=? and budget_id=? and status='ACTIVE'", Integer.class, fixture.accountId(), fixture.budgetId())).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean createIfAvailable(CountDownLatch ready, Fixture fixture, Long categoryId, CategoryBudgetScope scope) throws InterruptedException {
        ready.countDown();
        ready.await();
        try {
            budgetManagement.createSubBudget(new CreateSubBudgetCommand(fixture.accountId(), fixture.budgetId(), categoryId, null,
                    "Concurrent", Money.cop(new java.math.BigDecimal("100000")), scope));
            return true;
        } catch (ConflictException ex) {
            return false;
        }
    }

    private Fixture fixture() {
        Long userId = jdbc.queryForObject("insert into users (email,password_hash,full_name,status) values (?,?,?,?) returning id", Long.class, "concurrent-" + System.nanoTime() + "@example.com", "hash", "Concurrent", "ACTIVE");
        Long participantId = jdbc.queryForObject("insert into participants (user_id,display_name,status) values (?,?,?) returning id", Long.class, userId, "Concurrent", "ACTIVE");
        Long accountId = jdbc.queryForObject("insert into accounts (name,status) values (?,?) returning id", Long.class, "Concurrent budget", "ACTIVE");
        jdbc.update("insert into account_participants (account_id,participant_id,role,status) values (?,?,?,?)", accountId, participantId, "ACCOUNT_ADMIN", "ACTIVE");
        Long budgetId = jdbc.queryForObject("insert into budgets (account_id,year,month,name,status) values (?,?,?,?,?) returning id", Long.class, accountId, 2026, 5, "Concurrent", "ACTIVE");
        Long rootId = jdbc.queryForObject("insert into categories (account_id,name,normalized_name,type,status) values (?,?,?,?,?) returning id", Long.class, accountId, "Root", "root-" + accountId, "EXPENSE", "ACTIVE");
        Long childId = jdbc.queryForObject("insert into categories (account_id,parent_category_id,name,normalized_name,type,status) values (?,?,?,?,?,?) returning id", Long.class, accountId, rootId, "Child", "child-" + accountId, "EXPENSE", "ACTIVE");
        return new Fixture(accountId, participantId, budgetId, rootId, childId);
    }

    private record Fixture(Long accountId, Long participantId, Long budgetId, Long rootCategoryId, Long childCategoryId) { }

    @TestConfiguration
    static class TestConfig {
        @Bean @Primary TestCurrentUserProvider testCurrentUserProvider() { return new TestCurrentUserProvider(); }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final AtomicReference<Long> participantId = new AtomicReference<>();
        void setParticipantId(Long id) { participantId.set(id); }
        @Override public Optional<CurrentUser> currentUser() {
            return Optional.of(new CurrentUser(1L, participantId.get(), "concurrent@example.com", Set.of("USER"), true));
        }
    }
}
