package com.easyfinance.budgets.infrastructure.persistence;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.budgets.application.port.out.SubBudgetRepositoryPort;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.infrastructure.lock.AccountWriteLock;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = EasyFinanceApplication.class)
@ActiveProfiles("test")
@Testcontainers
class SubBudgetScopeConcurrencyIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AccountWriteLock accountWriteLock;
    @Autowired SubBudgetRepositoryPort subBudgetRepository;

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
            Future<Boolean> root = pool.submit(() -> createIfAvailable(tx, ready, fixture, fixture.rootCategoryId(), CategoryBudgetScope.DESCENDANTS));
            Future<Boolean> child = pool.submit(() -> createIfAvailable(tx, ready, fixture, fixture.childCategoryId(), CategoryBudgetScope.EXACT));

            List<Boolean> committed = List.of(root.get(), child.get());
            assertThat(committed).containsExactlyInAnyOrder(true, false);
            assertThat(jdbc.queryForObject("select count(*) from sub_budgets where account_id=? and budget_id=? and status='ACTIVE'", Integer.class, fixture.accountId(), fixture.budgetId())).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean createIfAvailable(TransactionTemplate tx, CountDownLatch ready, Fixture fixture, Long categoryId, CategoryBudgetScope scope) throws InterruptedException, ExecutionException {
        ready.countDown();
        ready.await();
        try {
            tx.executeWithoutResult(status -> {
                accountWriteLock.lockWrite(fixture.accountId());
                if (subBudgetRepository.existsActiveOverlappingCategory(fixture.accountId(), fixture.budgetId(), null, categoryId, scope, null)) {
                    throw new ConflictException("BUDGET_CATEGORY_SCOPE_OVERLAP", "Overlapping category scope.");
                }
                jdbc.update("insert into sub_budgets (account_id,budget_id,category_id,name,planned_amount,planned_currency,spent_amount,spent_currency,status,source_type,category_scope) values (?,?,?,?,?,?,?,?,?,?,?)",
                        fixture.accountId(), fixture.budgetId(), categoryId, "Concurrent", 100000, "COP", 0, "COP", "ACTIVE", "MANUAL", scope.name());
            });
            return true;
        } catch (ConflictException ex) {
            return false;
        }
    }

    private Fixture fixture() {
        Long accountId = jdbc.queryForObject("insert into accounts (name,status) values (?,?) returning id", Long.class, "Concurrent budget", "ACTIVE");
        Long budgetId = jdbc.queryForObject("insert into budgets (account_id,year,month,name,status) values (?,?,?,?,?) returning id", Long.class, accountId, 2026, 5, "Concurrent", "ACTIVE");
        Long rootId = jdbc.queryForObject("insert into categories (account_id,name,normalized_name,type,status) values (?,?,?,?,?) returning id", Long.class, accountId, "Root", "root-" + accountId, "EXPENSE", "ACTIVE");
        Long childId = jdbc.queryForObject("insert into categories (account_id,parent_category_id,name,normalized_name,type,status) values (?,?,?,?,?,?) returning id", Long.class, accountId, rootId, "Child", "child-" + accountId, "EXPENSE", "ACTIVE");
        return new Fixture(accountId, budgetId, rootId, childId);
    }

    private record Fixture(Long accountId, Long budgetId, Long rootCategoryId, Long childCategoryId) { }
}
