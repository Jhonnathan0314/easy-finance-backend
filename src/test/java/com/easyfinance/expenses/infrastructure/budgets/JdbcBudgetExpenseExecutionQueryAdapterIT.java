package com.easyfinance.expenses.infrastructure.budgets;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = EasyFinanceApplication.class)
@ActiveProfiles("test")
@Testcontainers
class JdbcBudgetExpenseExecutionQueryAdapterIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired JdbcBudgetExpenseExecutionQueryAdapter adapter;

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Test
    void countsParentAndChildExpensesOnceForBothScopeOrdersAndConsumers() {
        Fixture fixture = fixture();
        insertExpense(fixture, fixture.parentCategoryId(), fixture.participantId(), 100);
        insertExpense(fixture, fixture.childCategoryId(), fixture.participantId(), 50);
        insertExpense(fixture, fixture.childCategoryId(), fixture.otherParticipantId(), 25);

        var participantExactThenDescendants = adapter.sumManualExecutionByCategoryParticipantScope(
                fixture.accountId(), fixture.from(), fixture.to(), List.of(
                        new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(fixture.parentCategoryId(), fixture.participantId(), CategoryBudgetScope.EXACT),
                        new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(fixture.parentCategoryId(), fixture.participantId(), CategoryBudgetScope.DESCENDANTS)));
        var participantDescendantsThenExact = adapter.sumManualExecutionByCategoryParticipantScope(
                fixture.accountId(), fixture.from(), fixture.to(), List.of(
                        new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(fixture.parentCategoryId(), fixture.participantId(), CategoryBudgetScope.DESCENDANTS),
                        new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(fixture.parentCategoryId(), fixture.participantId(), CategoryBudgetScope.EXACT)));

        var key = new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(fixture.parentCategoryId(), fixture.participantId());
        assertThat(participantExactThenDescendants).containsEntry(key, new BigDecimal("150.00"));
        assertThat(participantDescendantsThenExact).containsEntry(key, new BigDecimal("150.00"));

        var global = adapter.sumManualExecutionByCategoryScope(
                fixture.accountId(), fixture.from(), fixture.to(), List.of(
                        new BudgetExpenseExecutionQueryPort.CategoryScopeKey(fixture.parentCategoryId(), CategoryBudgetScope.DESCENDANTS),
                        new BudgetExpenseExecutionQueryPort.CategoryScopeKey(fixture.parentCategoryId(), CategoryBudgetScope.EXACT)));
        assertThat(global).containsEntry(fixture.parentCategoryId(), new BigDecimal("175.00"));
    }

    private Fixture fixture() {
        Long accountId = jdbc.queryForObject("insert into accounts (name,status) values (?,?) returning id", Long.class, "Execution scopes " + System.nanoTime(), "ACTIVE");
        Long participantId = participant("scope-one");
        Long otherParticipantId = participant("scope-two");
        jdbc.update("insert into account_participants (account_id,participant_id,role,status) values (?,?,?,?)", accountId, participantId, "ACCOUNT_MEMBER", "ACTIVE");
        jdbc.update("insert into account_participants (account_id,participant_id,role,status) values (?,?,?,?)", accountId, otherParticipantId, "ACCOUNT_MEMBER", "ACTIVE");
        Long parent = jdbc.queryForObject("insert into categories (account_id,name,normalized_name,type,status) values (?,?,?,?,?) returning id", Long.class, accountId, "Parent", "parent-" + accountId, "EXPENSE", "ACTIVE");
        Long child = jdbc.queryForObject("insert into categories (account_id,parent_category_id,name,normalized_name,type,status) values (?,?,?,?,?,?) returning id", Long.class, accountId, parent, "Child", "child-" + accountId, "EXPENSE", "ACTIVE");
        Long paymentMethod = jdbc.queryForObject("insert into payment_methods (account_id,name,normalized_name,type,status) values (?,?,?,?,?) returning id", Long.class, accountId, "Cash", "cash-" + accountId, "CASH", "ACTIVE");
        return new Fixture(accountId, parent, child, paymentMethod, participantId, otherParticipantId, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31));
    }

    private Long participant(String suffix) {
        Long user = jdbc.queryForObject("insert into users (email,password_hash,full_name,status) values (?,?,?,?) returning id", Long.class, suffix + "-" + System.nanoTime() + "@example.com", "hash", suffix, "ACTIVE");
        return jdbc.queryForObject("insert into participants (user_id,display_name,status) values (?,?,?) returning id", Long.class, user, suffix, "ACTIVE");
    }

    private void insertExpense(Fixture fixture, Long categoryId, Long participantId, int amount) {
        jdbc.update("insert into expenses (account_id,category_id,payment_method_id,participant_id,description,amount,currency,expense_date,payment_state,status,expense_type) values (?,?,?,?,?,?,?,?,?,?,?)",
                fixture.accountId(), categoryId, fixture.paymentMethodId(), participantId, "Scope expense", amount, "COP", LocalDate.of(2027, 1, 10), "PAID", "ACTIVE", "SIMPLE");
    }

    private record Fixture(Long accountId, Long parentCategoryId, Long childCategoryId, Long paymentMethodId,
                           Long participantId, Long otherParticipantId, LocalDate from, LocalDate to) { }
}
