package com.easyfinance.expenses.infrastructure.persistence;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.application.query.CreditCardClosingQuery;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.shared.application.PageQuery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.easyfinance.support.SqlConstraintAssertions.violatesConstraint;

@SpringBootTest(classes = EasyFinanceApplication.class)
@ActiveProfiles("test")
@Testcontainers
class ExpensesSchemaIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ExpenseRepositoryPort expenseRepository;

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Test
    void expenseRequiresPositiveCopAmount() {
        var fixture = createFixture();

        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                fixture.accountId(),
                fixture.categoryId(),
                fixture.paymentMethodId(),
                fixture.participantId(),
                "Lunch",
                0,
                "COP",
                java.time.LocalDate.parse("2026-05-09"),
                "PAID",
                "ACTIVE",
                "SIMPLE"
        )).isInstanceOf(DataAccessException.class)
                .satisfies(violatesConstraint("chk_expenses_amount_positive"));
    }

    @Test
    void expenseRejectsUnsupportedCurrency() {
        var fixture = createFixture();

        assertThatThrownBy(() -> jdbcTemplate.update(
                """
                INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                fixture.accountId(),
                fixture.categoryId(),
                fixture.paymentMethodId(),
                fixture.participantId(),
                "Lunch",
                12000,
                "USD",
                java.time.LocalDate.parse("2026-05-09"),
                "PAID",
                "ACTIVE",
                "SIMPLE"
        )).isInstanceOf(DataAccessException.class)
                .satisfies(violatesConstraint("chk_expenses_currency"));
    }

    @Test
    void validExpenseWithSameAccountCatalogsAndParticipantMembershipWorks() {
        var fixture = createFixture();

        assertThatCode(() -> insertExpense(
                fixture.accountId(),
                fixture.categoryId(),
                fixture.paymentMethodId(),
                fixture.participantId()
        )).doesNotThrowAnyException();
    }

    @Test
    void expenseRejectsCategoryFromAnotherAccount() {
        var fixture = createFixture();
        var other = createFixture();

        assertThatThrownBy(() -> insertExpense(
                fixture.accountId(),
                other.categoryId(),
                fixture.paymentMethodId(),
                fixture.participantId()
        )).isInstanceOf(DataAccessException.class)
                .satisfies(violatesConstraint("fk_expenses_account_category"));
    }

    @Test
    void expenseRejectsPaymentMethodFromAnotherAccount() {
        var fixture = createFixture();
        var other = createFixture();

        assertThatThrownBy(() -> insertExpense(
                fixture.accountId(),
                fixture.categoryId(),
                other.paymentMethodId(),
                fixture.participantId()
        )).isInstanceOf(DataAccessException.class)
                .satisfies(violatesConstraint("fk_expenses_account_payment_method"));
    }

    @Test
    void expenseRejectsParticipantWithoutAccountMembership() {
        var fixture = createFixture();
        var otherParticipantId = createParticipant();

        assertThatThrownBy(() -> insertExpense(
                fixture.accountId(),
                fixture.categoryId(),
                fixture.paymentMethodId(),
                otherParticipantId
        )).isInstanceOf(DataAccessException.class)
                .satisfies(violatesConstraint("fk_expenses_account_participant"));
    }

    @Test
    void listExpensesSearchMatchesDescriptionCaseInsensitiveAndKeepsAccountScope() {
        var fixture = createFixture();
        var other = createFixture();
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Mercado Junio", "PAID", "ACTIVE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Taxi", "PAID", "ACTIVE");
        insertExpense(other.accountId(), other.categoryId(), other.paymentMethodId(), other.participantId(), "Mercado Otra Cuenta", "PAID", "ACTIVE");

        var page = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "mercado",
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));

        assertThat(page.content()).extracting("description").containsExactly("Mercado Junio");
    }

    @Test
    void debtPaymentSearchIncludesAssociatedDescriptionsAndDebtNameBeforeDeduplicationAndPagination() {
        var fixture = createFixture();
        Long debtId = jdbcTemplate.queryForObject(
                """
                INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, scheduled_total_amount,
                                   remaining_amount, start_date, state)
                VALUES (?, ?, 'MANUAL', 'Hipotecario Casa 82', 3000000, 3000000, 3000000, '2026-01-01', 'ACTIVE')
                RETURNING id
                """,
                Long.class, fixture.accountId(), fixture.participantId());

        for (int month = 1; month <= 3; month++) {
            Long paymentId = jdbcTemplate.queryForObject(
                    """
                    INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount,
                                               interest_amount, payment_date, status)
                    VALUES (?, ?, ?, 'INSTALLMENT', 100000, 100000, 0, ?, 'ACTIVE')
                    RETURNING id
                    """,
                    Long.class, fixture.accountId(), debtId, fixture.participantId(), LocalDate.of(2026, month, 15));
            insertDebtExpense(fixture, debtId, paymentId, "DEBT_PAYMENT cuota técnica", true);
            if (month < 3) {
                insertDebtExpense(fixture, debtId, paymentId, "Cuota " + month, false);
            }
        }

        var firstPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(), null, null, null, null, null, null, null, null,
                "hipo", null, PageQuery.of(0, 2), "expenseDate,asc"));
        var secondPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(), null, null, null, null, null, null, null, null,
                "hipo", null, PageQuery.of(1, 2), "expenseDate,asc"));

        assertThat(firstPage.totalElements()).isEqualTo(3);
        assertThat(firstPage.content()).hasSize(2);
        assertThat(secondPage.content()).hasSize(1);
        var allVisible = java.util.stream.Stream.concat(firstPage.content().stream(), secondPage.content().stream()).toList();
        var visiblePaymentIds = allVisible.stream()
                .map(expense -> expense.sourceDebtPaymentId() != null ? expense.sourceDebtPaymentId()
                        : expense.reconciliation() == null ? null : expense.reconciliation().debtPaymentId())
                .toList();
        assertThat(visiblePaymentIds).hasSize(3).doesNotHaveDuplicates().doesNotContainNull();
    }

    @Test
    void listExpensesBlankSearchIsIgnoredAndSearchCombinesWithPaymentState() {
        var fixture = createFixture();
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Mercado Pagado", "PAID", "ACTIVE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Mercado Pendiente", "PENDING", "ACTIVE");

        var blankSearchPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "   ",
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));
        var filteredPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                ExpensePaymentState.PAID,
                null,
                null,
                "MERcado",
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));

        assertThat(blankSearchPage.content()).hasSize(2);
        assertThat(filteredPage.content()).extracting("description").containsExactly("Mercado Pagado");
    }

    @Test
    void listExpensesCanFilterByExpenseType() {
        var fixture = createFixture();
        var other = createFixture();
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Simple", "PAID", "ACTIVE", "SIMPLE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Installment", "PENDING", "ACTIVE", "INSTALLMENT");
        insertExpense(other.accountId(), other.categoryId(), other.paymentMethodId(), other.participantId(), "Other Installment", "PENDING", "ACTIVE", "INSTALLMENT");

        var allTypesPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));
        var simplePage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                ExpenseType.SIMPLE,
                null,
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));
        var installmentPage = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                ExpenseType.INSTALLMENT,
                null,
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));

        assertThat(allTypesPage.content()).extracting("description").containsExactlyInAnyOrder("Simple", "Installment");
        assertThat(simplePage.content()).extracting("description").containsExactly("Simple");
        assertThat(installmentPage.content()).extracting("description").containsExactly("Installment");
    }

    @Test
    void listExpensesCanFilterByMultipleCategoryAndPaymentMethodIds() {
        var fixture = createFixture();
        Long otherCategoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                fixture.accountId(),
                "Transport " + System.nanoTime(),
                "transport-" + System.nanoTime(),
                "EXPENSE",
                "ACTIVE"
        );
        Long otherPaymentMethodId = jdbcTemplate.queryForObject(
                "INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                fixture.accountId(),
                "Other card " + System.nanoTime(),
                "other-card-" + System.nanoTime(),
                "CREDIT_CARD",
                "ACTIVE"
        );
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Groceries", "PAID", "ACTIVE");
        insertExpense(fixture.accountId(), otherCategoryId, fixture.paymentMethodId(), fixture.participantId(), "Taxi", "PAID", "ACTIVE");
        insertExpense(fixture.accountId(), fixture.categoryId(), otherPaymentMethodId, fixture.participantId(), "Groceries other card", "PAID", "ACTIVE");
        insertExpense(fixture.accountId(), otherCategoryId, otherPaymentMethodId, fixture.participantId(), "Unrelated", "PAID", "ACTIVE");

        var byCategory = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                List.of(fixture.categoryId(), otherCategoryId),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));
        var byPaymentMethod = expenseRepository.findAll(new ListExpensesQuery(
                fixture.accountId(),
                null,
                null,
                null,
                List.of(fixture.paymentMethodId()),
                null,
                null,
                null,
                null,
                null,
                null,
                PageQuery.of(0, 20),
                "expenseDate,asc"
        ));

        assertThat(byCategory.content()).extracting("description")
                .containsExactlyInAnyOrder("Groceries", "Taxi", "Groceries other card", "Unrelated");
        assertThat(byPaymentMethod.content()).extracting("description")
                .containsExactlyInAnyOrder("Groceries", "Taxi");
    }

    @Test
    void findEligibleForClosingExcludesPaidCancelledInstallmentAndOtherPaymentMethods() {
        var fixture = createFixture();
        Long otherPaymentMethodId = jdbcTemplate.queryForObject(
                "INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                fixture.accountId(),
                "Other card " + System.nanoTime(),
                "other-card-" + System.nanoTime(),
                "CREDIT_CARD",
                "ACTIVE"
        );
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Pending", "PENDING", "ACTIVE", "SIMPLE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Partial", "PARTIAL", "ACTIVE", "SIMPLE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Already paid", "PAID", "ACTIVE", "SIMPLE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Cancelled", "PENDING", "CANCELLED", "SIMPLE");
        insertExpense(fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(), "Installment", "PENDING", "ACTIVE", "INSTALLMENT");
        insertExpense(fixture.accountId(), fixture.categoryId(), otherPaymentMethodId, fixture.participantId(), "Other card", "PENDING", "ACTIVE", "SIMPLE");

        var eligible = expenseRepository.findEligibleForClosing(new CreditCardClosingQuery(
                fixture.accountId(),
                fixture.paymentMethodId(),
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31)
        ));

        assertThat(eligible).extracting("description").containsExactlyInAnyOrder("Pending", "Partial");
    }

    private Fixture createFixture() {
        Long participantId = createParticipant();
        Long accountId = jdbcTemplate.queryForObject(
                "INSERT INTO accounts (name, status) VALUES (?, ?) RETURNING id",
                Long.class,
                "Expenses " + System.nanoTime(),
                "ACTIVE"
        );
        jdbcTemplate.update(
                "INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, ?, ?)",
                accountId,
                participantId,
                "ACCOUNT_MEMBER",
                "ACTIVE"
        );
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                accountId,
                "Food " + System.nanoTime(),
                "food-" + System.nanoTime(),
                "EXPENSE",
                "ACTIVE"
        );
        Long paymentMethodId = jdbcTemplate.queryForObject(
                "INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                accountId,
                "Cash " + System.nanoTime(),
                "cash-" + System.nanoTime(),
                "CASH",
                "ACTIVE"
        );
        return new Fixture(accountId, categoryId, paymentMethodId, participantId);
    }

    private Long createParticipant() {
        Long userId = jdbcTemplate.queryForObject(
                "INSERT INTO users (email, password_hash, full_name, status) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class,
                "expense-" + System.nanoTime() + "@example.com",
                "hash",
                "Expense User",
                "ACTIVE"
        );
        return jdbcTemplate.queryForObject(
                "INSERT INTO participants (user_id, display_name, status) VALUES (?, ?, ?) RETURNING id",
                Long.class,
                userId,
                "Expense User",
                "ACTIVE"
        );
    }

    private void insertExpense(Long accountId, Long categoryId, Long paymentMethodId, Long participantId) {
        insertExpense(accountId, categoryId, paymentMethodId, participantId, "Lunch", "PAID", "ACTIVE");
    }

    private void insertExpense(
            Long accountId,
            Long categoryId,
            Long paymentMethodId,
            Long participantId,
            String description,
            String paymentState,
            String status
    ) {
        insertExpense(accountId, categoryId, paymentMethodId, participantId, description, paymentState, status, "SIMPLE");
    }

    private void insertDebtExpense(Fixture fixture, Long debtId, Long paymentId, String description, boolean technical) {
        Long reconciledBy = technical ? null : jdbcTemplate.queryForObject(
                "SELECT user_id FROM participants WHERE id = ?",
                Long.class,
                fixture.participantId());
        jdbcTemplate.update(
                """
                INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount,
                                      currency, expense_date, payment_state, status, expense_type, source_type,
                                      source_debt_payment_id, source_debt_id, reconciled_debt_payment_id,
                                      reconciliation_difference_treatment, reconciled_at, reconciled_by)
                VALUES (?, ?, ?, ?, ?, 100000, 'COP', '2026-01-15', 'PAID', 'ACTIVE', 'SIMPLE', ?, ?, ?, ?, ?, ?, ?)
                """,
                fixture.accountId(), fixture.categoryId(), fixture.paymentMethodId(), fixture.participantId(),
                description, technical ? "DEBT_PAYMENT" : "MANUAL", technical ? paymentId : null,
                technical ? debtId : null,
                technical ? null : paymentId,
                technical ? null : "PAYMENT_ONLY",
                technical ? null : java.sql.Timestamp.valueOf(java.time.LocalDateTime.now()),
                reconciledBy);
    }

    private void insertExpense(
            Long accountId,
            Long categoryId,
            Long paymentMethodId,
            Long participantId,
            String description,
            String paymentState,
            String status,
            String expenseType
    ) {
        jdbcTemplate.update(
                """
                INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                accountId,
                categoryId,
                paymentMethodId,
                participantId,
                description,
                12000,
                "COP",
                java.time.LocalDate.parse("2026-05-09"),
                paymentState,
                status,
                expenseType
        );
    }

    private record Fixture(Long accountId, Long categoryId, Long paymentMethodId, Long participantId) {
    }
}
