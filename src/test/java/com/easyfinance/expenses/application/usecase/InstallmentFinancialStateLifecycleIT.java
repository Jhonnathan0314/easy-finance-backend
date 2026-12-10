package com.easyfinance.expenses.application.usecase;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.CancelDebtPort;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.expenses.application.port.in.GetExpensePort;
import com.easyfinance.expenses.application.port.in.ListExpensesPort;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.InstallmentFinancialState;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.Test;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-04: end-to-end transitions through the real debt flows (derived state, no sync, no side effects). */
@SpringBootTest(classes = {EasyFinanceApplication.class, InstallmentFinancialStateLifecycleIT.TestConfig.class})
@ActiveProfiles("test")
@Testcontainers
class InstallmentFinancialStateLifecycleIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private CreateInstallmentExpensePort createPort;
    @Autowired
    private GetExpensePort getPort;
    @Autowired
    private ListExpensesPort listPort;
    @Autowired
    private RegisterDebtPaymentPort registerPort;
    @Autowired
    private CancelDebtPaymentPort cancelPaymentPort;
    @Autowired
    private CancelDebtPort cancelDebtPort;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TestCurrentUserProvider currentUser;

    private record Fixture(Long accountId, Long participantId, Long otherParticipantId, Long categoryId, Long paymentMethodId) {
    }

    private Fixture fixture() {
        Long userId = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?, 'h', 'U', 'ACTIVE') RETURNING id", Long.class, "ef04-" + System.nanoTime() + "@example.com");
        Long participantId = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?, 'U', 'ACTIVE') RETURNING id", Long.class, userId);
        Long userId2 = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?, 'h', 'U2', 'ACTIVE') RETURNING id", Long.class, "ef04b-" + System.nanoTime() + "@example.com");
        Long other = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?, 'U2', 'ACTIVE') RETURNING id", Long.class, userId2);
        Long accountId = jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?, 'ACTIVE') RETURNING id", Long.class, "EF04 " + System.nanoTime());
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_ADMIN', 'ACTIVE')", accountId, participantId);
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?, ?, 'ACCOUNT_MEMBER', 'ACTIVE')", accountId, other);
        Long categoryId = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, 'Tech', ?, 'EXPENSE', 'ACTIVE') RETURNING id", Long.class, accountId, "tech-" + System.nanoTime());
        Long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?, 'Card', ?, 'CREDIT_CARD', 'ACTIVE') RETURNING id", Long.class, accountId, "card-" + System.nanoTime());
        return new Fixture(accountId, participantId, other, categoryId, pm);
    }

    private Map<String, Object> snapshot(Long accountId) {
        return Map.of(
                "expenses", jdbc.queryForList("SELECT id, amount, payment_state, status, expense_type FROM expenses WHERE account_id = ? ORDER BY id", accountId),
                "debts", jdbc.queryForList("SELECT id, total_amount, remaining_amount, state FROM debts WHERE account_id = ? ORDER BY id", accountId),
                "payments", jdbc.queryForList("SELECT id, capital_amount, interest_amount, status FROM debt_payments WHERE account_id = ? ORDER BY id", accountId)
        );
    }

    private ExpenseResponse create(Fixture f, String description) {
        return createPort.createInstallmentExpense(new CreateInstallmentExpenseCommand(f.accountId(), null, f.categoryId(), f.paymentMethodId(), description,
                Money.cop(new BigDecimal("1000000")), LocalDate.of(2026, 5, 1), 4, Money.cop(new BigDecimal("300000")), LocalDate.of(2026, 6, 1), null, null));
    }

    private Long debtIdOf(Long expenseId) {
        return jdbc.queryForObject("SELECT id FROM debts WHERE origin_expense_id = ?", Long.class, expenseId);
    }

    private Long pay(Fixture f, Long debtId, String capital, String interest) {
        var response = registerPort.registerDebtPayment(new RegisterDebtPaymentCommand(f.accountId(), f.participantId(), debtId,
                new BigDecimal(interest).signum() > 0 || new BigDecimal(capital).signum() == 0 ? DebtPaymentType.INSTALLMENT : DebtPaymentType.CAPITAL_PAYMENT,
                Money.cop(new BigDecimal(capital)), Money.cop(new BigDecimal(interest)), LocalDate.of(2026, 7, 1), null, false, null, null, null));
        return jdbc.queryForObject("SELECT MAX(id) FROM debt_payments WHERE debt_id = ?", Long.class, debtId);
    }

    private ExpenseResponse get(Fixture f, Long id) {
        return getPort.getExpense(f.accountId(), id);
    }

    @Test
    void stateFollowsPaymentsCancellationsAndReopeningWithoutTouchingTheExpense() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        ExpenseResponse created = create(f, "Laptop");
        // regresion: la compra a cuotas siempre nace PENDING (CreateInstallmentExpenseRequest no admite paymentState)
        assertThat(created.paymentState()).isEqualTo("PENDING");
        assertThat(created.financialState()).isEqualTo("PENDING");
        assertThat(created.installmentDebt().originalCapital()).isEqualByComparingTo("1000000");
        assertThat(created.installmentDebt().pendingCapital()).isEqualByComparingTo("1000000");
        Long id = created.id();
        Long debtId = debtIdOf(id);
        assertThat(created.installmentDebt().debtId()).isEqualTo(debtId);

        pay(f, debtId, "0", "50000");
        assertThat(get(f, id).financialState()).isEqualTo("PENDING");
        assertThat(get(f, id).installmentDebt().interestPaid()).isEqualByComparingTo("50000");

        Long partial = pay(f, debtId, "400000", "10000");
        ExpenseResponse afterPartial = get(f, id);
        assertThat(afterPartial.financialState()).isEqualTo("PARTIALLY_PAID");
        assertThat(afterPartial.installmentDebt().amortizedCapital()).isEqualByComparingTo("400000");
        assertThat(afterPartial.installmentDebt().pendingCapital()).isEqualByComparingTo("600000");
        assertThat(afterPartial.installmentDebt().consistent()).isTrue();

        // cancelar un pago de capital confirmado recalcula solo (no cuenta mas) y se puede volver a pagar
        cancelPaymentPort.cancelDebtPayment(f.accountId(), debtId, partial);
        ExpenseResponse reopened = get(f, id);
        assertThat(reopened.financialState()).isEqualTo("PENDING");
        assertThat(reopened.installmentDebt().amortizedCapital()).isEqualByComparingTo("0");
        assertThat(reopened.installmentDebt().interestPaid()).isEqualByComparingTo("50000");
        pay(f, debtId, "400000", "0");
        assertThat(get(f, id).financialState()).isEqualTo("PARTIALLY_PAID");

        pay(f, debtId, "600000", "0");
        ExpenseResponse settled = get(f, id);
        assertThat(settled.financialState()).isEqualTo("SETTLED");
        assertThat(settled.installmentDebt().debtState()).isEqualTo("PAID");
        assertThat(settled.installmentDebt().pendingCapital()).isEqualByComparingTo("0");
        assertThat(settled.paymentState()).isEqualTo("PENDING");
        assertThat(settled.expenseType()).isEqualTo("INSTALLMENT");
        // SETTLED no convierte la compra en gasto simple pagado: ningun gasto SIMPLE aparece
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND expense_type = 'SIMPLE'", Long.class, f.accountId())).isZero();

        var before = snapshot(f.accountId());
        assertThat(listPort.listExpenses(new ListExpensesQuery(f.accountId(), null, null, null, null, null, null, null, null, null, null, List.of(InstallmentFinancialState.SETTLED), new PageQuery(0, 20), null)).totalElements()).isEqualTo(1);
        assertThat(snapshot(f.accountId())).isEqualTo(before); // lectura pura
    }

    @Test
    void cancellingTheDebtCancelsThePurchaseAndYieldsNoActiveObligation() {
        Fixture f = fixture();
        currentUser.set(f.participantId());
        Long id = create(f, "Cancelable").id();
        cancelDebtPort.cancelDebt(f.accountId(), debtIdOf(id));
        ExpenseResponse r = listPort.listExpenses(new ListExpensesQuery(f.accountId(), null, null, null, null, null, null, ExpenseStatus.CANCELLED, null, null, null,
                List.of(InstallmentFinancialState.NO_ACTIVE_OBLIGATION), new PageQuery(0, 20), null)).content().get(0);
        assertThat(r.id()).isEqualTo(id);
        assertThat(r.status()).isEqualTo("CANCELLED");
        assertThat(r.financialState()).isEqualTo("NO_ACTIVE_OBLIGATION");
        assertThat(r.installmentDebt().debtState()).isEqualTo("CANCELLED");
        // listado por defecto (ACTIVE) no la muestra
        assertThat(listPort.listExpenses(new ListExpensesQuery(f.accountId(), null, null, null, null, null, null, null, null, null, null,
                List.of(InstallmentFinancialState.NO_ACTIVE_OBLIGATION), new PageQuery(0, 20), null)).totalElements()).isZero();
    }

    @TestConfiguration
    static class TestConfig {
        @Bean
        @Primary
        TestCurrentUserProvider lifecycleCurrentUserProvider() {
            return new TestCurrentUserProvider();
        }
    }

    static class TestCurrentUserProvider implements CurrentUserProvider {
        private final AtomicReference<Long> participantId = new AtomicReference<>();

        void set(Long id) {
            participantId.set(id);
        }

        @Override
        public Optional<CurrentUser> currentUser() {
            return Optional.of(new CurrentUser(1L, participantId.get(), "ef04@example.com", Set.of("USER"), true));
        }
    }
}
