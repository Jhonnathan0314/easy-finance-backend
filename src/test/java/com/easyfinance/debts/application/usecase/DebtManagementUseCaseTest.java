package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.port.out.AccountParticipantRepositoryPort;
import com.easyfinance.accounts.application.port.out.AccountRepositoryPort;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.Account;
import com.easyfinance.accounts.domain.model.AccountParticipant;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.accounts.domain.model.AccountParticipantStatus;
import com.easyfinance.accounts.domain.model.AccountStatus;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.debts.application.command.CreateInstallmentExpenseDebtCommand;
import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.ExpenseOriginValidationPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtSourceType;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DebtManagementUseCaseTest {

    private final CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
    private final AccountRepositoryPort accountRepository = mock(AccountRepositoryPort.class);
    private final AccountParticipantRepositoryPort accountParticipantRepository = mock(AccountParticipantRepositoryPort.class);
    private final ExpenseOriginValidationPort expenseOriginValidationPort = mock(ExpenseOriginValidationPort.class);
    private final BudgetDebtImpactPort budgetDebtImpactPort = mock(BudgetDebtImpactPort.class);
    private final DebtRepositoryPort debtRepository = mock(DebtRepositoryPort.class);
    private final DebtPaymentRepositoryPort debtPaymentRepository = mock(DebtPaymentRepositoryPort.class);
    private final com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort expenseReconciliationPort = mock(com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort.class);
    private final AccountAuthorizationService authorizationService = new AccountAuthorizationService(accountRepository, accountParticipantRepository);
    private final AssignedParticipantValidator assignedParticipantValidator = new AssignedParticipantValidator(accountParticipantRepository);
    private final DebtManagementUseCase useCase = new DebtManagementUseCase(currentUserProvider, authorizationService, assignedParticipantValidator, expenseOriginValidationPort, budgetDebtImpactPort, debtRepository, debtPaymentRepository, expenseReconciliationPort);

    @BeforeEach
    void setUp() {
        when(currentUserProvider.currentUser()).thenReturn(Optional.of(new CurrentUser(1L, 10L, "user@example.com", Set.of("USER"), true)));
    }

    @Test
    void memberCreatesManualDebt() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createManualDebt(manualCommand());

        assertThat(response.sourceType()).isEqualTo("MANUAL");
        assertThat(response.participantId()).isEqualTo(10L);
        assertThat(response.remainingAmount()).isEqualByComparingTo(response.totalAmount());
    }

    @Test
    void memberCreatesManualDebtWithInitialRemainingBalance() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var command = new CreateManualDebtCommand(1L, null, "Loan", null, Money.cop(new BigDecimal("100000")), null, null, LocalDate.of(2026, 5, 11), null, null, Money.cop(new BigDecimal("60000")));
        var response = useCase.createManualDebt(command);

        assertThat(response.remainingAmount()).isEqualByComparingTo("60000.00");
        assertThat(response.totalAmount()).isEqualByComparingTo("100000.00");
    }

    @Test
    void adminCreatesManualDebtAssignedToAnotherActiveParticipant() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        givenAssignedParticipant(20L, AccountParticipantStatus.ACTIVE);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createManualDebt(manualCommand(20L));

        assertThat(response.sourceType()).isEqualTo("MANUAL");
        assertThat(response.participantId()).isEqualTo(20L);
    }

    @Test
    void memberCannotCreateManualDebtAssignedToAnotherParticipant() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);

        assertThatThrownBy(() -> useCase.createManualDebt(manualCommand(20L)))
                .isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("ASSIGNED_PARTICIPANT_NOT_ALLOWED"));

        verify(debtRepository, never()).save(any());
    }

    @Test
    void archivedAccountBlocksManualDebtCreation() {
        givenMemberAccess(AccountStatus.ARCHIVED, 10L);

        assertThatThrownBy(() -> useCase.createManualDebt(manualCommand()))
                .isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("ACCOUNT_NOT_ACTIVE"));
    }

    @Test
    void createDerivedDebtWorks() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 10L, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null));

        assertThat(response.sourceType()).isEqualTo("INSTALLMENT_EXPENSE");
        assertThat(response.participantId()).isEqualTo(10L);
        assertThat(response.totalAmount()).isEqualByComparingTo("1200000.00");
        assertThat(response.scheduledTotalAmount()).isEqualByComparingTo("1200000.00");
        assertThat(response.remainingAmount()).isEqualByComparingTo("1200000.00");
        assertThat(response.endDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        verify(expenseOriginValidationPort).validateInstallmentOrigin(1L, 99L);
    }

    @Test
    void createDerivedDebtWithoutParticipantFallsBackToCurrentUser() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, null, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null));

        assertThat(response.participantId()).isEqualTo(10L);
        verify(expenseOriginValidationPort).validateInstallmentOrigin(1L, 99L);
    }

    @Test
    void adminCreatesDerivedDebtAssignedToExpenseParticipant() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        givenAssignedParticipant(20L, AccountParticipantStatus.ACTIVE);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 20L, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null));

        assertThat(response.participantId()).isEqualTo(20L);
        ArgumentCaptor<CreateDebtBudgetImpactsCommand> impactsCaptor = ArgumentCaptor.forClass(CreateDebtBudgetImpactsCommand.class);
        verify(budgetDebtImpactPort).createImpactsForInstallmentDebt(impactsCaptor.capture());
        assertThat(impactsCaptor.getValue().participantId()).isEqualTo(20L);
    }

    @Test
    void memberCannotCreateDerivedDebtAssignedToAnotherParticipant() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);

        assertThatThrownBy(() -> useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 20L, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null)))
                .isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("ASSIGNED_PARTICIPANT_NOT_ALLOWED"));

        verify(expenseOriginValidationPort, never()).validateInstallmentOrigin(any(), any());
        verify(debtRepository, never()).save(any());
        verify(budgetDebtImpactPort, never()).createImpactsForInstallmentDebt(any());
    }

    @Test
    void createDerivedDebtSeparatesPrincipalAndScheduledTotal() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> persisted(invocation.getArgument(0)));

        var response = useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 10L, 99L, 7L, "Advance", null, Money.cop(new BigDecimal("1000000")), 12, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 6, 1), null));

        assertThat(response.totalAmount()).isEqualByComparingTo("1000000.00");
        assertThat(response.scheduledTotalAmount()).isEqualByComparingTo("1200000.00");
        assertThat(response.remainingAmount()).isEqualByComparingTo("1000000.00");
        assertThat(response.installmentAmount()).isEqualByComparingTo("100000.00");
        verify(expenseOriginValidationPort).validateInstallmentOrigin(1L, 99L);
    }

    @Test
    void createDerivedDebtWithSimpleOriginFails() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        doThrow(new BusinessRuleViolationException("DEBT_ORIGIN_EXPENSE_INVALID_TYPE", "Debt origin expense must be an INSTALLMENT expense."))
                .when(expenseOriginValidationPort).validateInstallmentOrigin(1L, 99L);

        assertThatThrownBy(() -> useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 10L, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_ORIGIN_EXPENSE_INVALID_TYPE"));
    }

    @Test
    void createDerivedDebtWithOriginFromAnotherAccountFails() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        doThrow(new NotFoundException("DEBT_ORIGIN_EXPENSE_NOT_FOUND", "Debt origin expense was not found."))
                .when(expenseOriginValidationPort).validateInstallmentOrigin(1L, 99L);

        assertThatThrownBy(() -> useCase.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(1L, 10L, 99L, 7L, "Laptop", null, Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.of(2026, 6, 1), null)))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_ORIGIN_EXPENSE_NOT_FOUND"));
    }

    @Test
    void getDebtOutsideAccountReturnsNotFound() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndId(1L, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.getDebt(1L, 99L))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_NOT_FOUND"));
    }

    @Test
    void cancelByOwnerWorks() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(manualDebt(5L, 10L, DebtState.ACTIVE)));
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.cancelDebt(1L, 5L);
    }

    @Test
    void cancelByAdminWorksForAnotherParticipantDebt() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(manualDebt(5L, 20L, DebtState.ACTIVE)));
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.cancelDebt(1L, 5L);
    }

    @Test
    void cancelByAnotherMemberFails() {
        givenMemberAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(manualDebt(5L, 20L, DebtState.ACTIVE)));

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(ForbiddenOperationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_CANCEL_NOT_ALLOWED"));
    }

    @Test
    void cancelDerivedDebtWithoutActivePaymentsCancelsDebtOriginExpenseAndImpacts() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(derivedDebt(5L, 20L)));
        when(debtPaymentRepository.existsActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(false);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.cancelDebt(1L, 5L);
        verify(expenseOriginValidationPort).cancelInstallmentOrigin(1L, 99L);
        verify(budgetDebtImpactPort).cancelActiveImpactsForDebt(1L, 5L);
    }

    @Test
    void cancelDerivedDebtWithActivePaymentsFails() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(derivedDebt(5L, 20L)));
        when(debtPaymentRepository.existsActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(true);

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DERIVED_DEBT_HAS_PAYMENTS"));
        verify(expenseOriginValidationPort, never()).cancelInstallmentOrigin(any(), any());
        verify(budgetDebtImpactPort, never()).cancelActiveImpactsForDebt(any(), any());
        verify(debtRepository, never()).save(any(Debt.class));
    }

    @Test
    void cancelDerivedDebtWithCancelledPaymentsOnlyIsAllowed() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(derivedDebt(5L, 20L)));
        when(debtPaymentRepository.existsActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(false);
        when(debtRepository.save(any(Debt.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.cancelDebt(1L, 5L);
        verify(expenseOriginValidationPort).cancelInstallmentOrigin(1L, 99L);
    }

    @Test
    void cancelDerivedDebtRollsBackWhenOriginExpenseCancellationFails() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(derivedDebt(5L, 20L)));
        when(debtPaymentRepository.existsActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(false);
        doThrow(new BusinessRuleViolationException("DEBT_ORIGIN_EXPENSE_NOT_ACTIVE", "Debt origin expense is not active."))
                .when(expenseOriginValidationPort).cancelInstallmentOrigin(1L, 99L);

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_ORIGIN_EXPENSE_NOT_ACTIVE"));
    }

    @Test
    void cancelDerivedDebtRollsBackWhenBudgetImpactCancellationFails() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(derivedDebt(5L, 20L)));
        when(debtPaymentRepository.existsActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(false);
        doThrow(new BusinessRuleViolationException("BUDGET_IMPACT_UPDATE_FAILED", "Debt payment could not be fully applied to budget impacts."))
                .when(budgetDebtImpactPort).cancelActiveImpactsForDebt(1L, 5L);

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_IMPACT_UPDATE_FAILED"));
        verify(debtRepository, never()).save(any(Debt.class));
    }

    @Test
    void cancelPaidDebtFailsWithDebtNotActive() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(manualDebt(5L, 20L, DebtState.PAID)));

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_NOT_ACTIVE"));
    }

    @Test
    void cancelCancelledDebtFailsWithAlreadyCancelled() {
        givenAdminAccess(AccountStatus.ACTIVE, 10L);
        when(debtRepository.findByAccountIdAndIdForUpdate(1L, 5L)).thenReturn(Optional.of(manualDebt(5L, 20L, DebtState.CANCELLED)));

        assertThatThrownBy(() -> useCase.cancelDebt(1L, 5L))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("DEBT_ALREADY_CANCELLED"));
    }

    private void givenMemberAccess(AccountStatus accountStatus, Long participantId) {
        when(accountRepository.findById(1L)).thenReturn(Optional.of(Account.restore(1L, "Home", null, accountStatus, Instant.now(), Instant.now())));
        when(accountParticipantRepository.findByAccountIdAndParticipantId(1L, participantId))
                .thenReturn(Optional.of(AccountParticipant.restore(1L, 1L, participantId, AccountParticipantRole.ACCOUNT_MEMBER, AccountParticipantStatus.ACTIVE, Instant.now(), null, null)));
    }

    private void givenAdminAccess(AccountStatus accountStatus, Long participantId) {
        when(accountRepository.findById(1L)).thenReturn(Optional.of(Account.restore(1L, "Home", null, accountStatus, Instant.now(), Instant.now())));
        when(accountParticipantRepository.findByAccountIdAndParticipantId(1L, participantId))
                .thenReturn(Optional.of(AccountParticipant.restore(1L, 1L, participantId, AccountParticipantRole.ACCOUNT_ADMIN, AccountParticipantStatus.ACTIVE, Instant.now(), null, null)));
    }

    private static CreateManualDebtCommand manualCommand() {
        return manualCommand(null);
    }

    private void givenAssignedParticipant(Long participantId, AccountParticipantStatus status) {
        when(accountParticipantRepository.findByAccountIdAndParticipantId(1L, participantId))
                .thenReturn(Optional.of(AccountParticipant.restore(1L, 1L, participantId, AccountParticipantRole.ACCOUNT_MEMBER, status, Instant.now(), null, null)));
    }

    private static CreateManualDebtCommand manualCommand(Long participantId) {
        return new CreateManualDebtCommand(1L, participantId, "Loan", null, Money.cop(new BigDecimal("100000")), null, null, LocalDate.of(2026, 5, 11), null, null);
    }

    private static Debt persisted(Debt debt) {
        return Debt.restore(5L, debt.accountId(), debt.participantId(), debt.originExpenseId(), debt.sourceType(), debt.name(), debt.description(), debt.totalAmount(), debt.scheduledTotalAmount(), debt.remainingBalance(), debt.installmentCount(), debt.installmentAmount(), debt.startDate(), debt.endDate(), debt.state(), debt.notes(), Instant.now(), Instant.now());
    }

    private static Debt manualDebt(Long id, Long participantId, DebtState state) {
        return Debt.restore(id, 1L, participantId, null, DebtSourceType.MANUAL, "Loan", null, Money.cop(new BigDecimal("100000")), Money.cop(new BigDecimal("100000")), Money.cop(new BigDecimal("100000")), null, null, LocalDate.now(), null, state, null, Instant.now(), Instant.now());
    }

    private static Debt derivedDebt(Long id, Long participantId) {
        return Debt.restore(id, 1L, participantId, 99L, DebtSourceType.INSTALLMENT_EXPENSE, "Laptop", null, Money.cop(new BigDecimal("1200000")), Money.cop(new BigDecimal("1200000")), Money.cop(new BigDecimal("1200000")), 6, Money.cop(new BigDecimal("200000")), LocalDate.now(), LocalDate.now().plusMonths(6), DebtState.ACTIVE, null, Instant.now(), Instant.now());
    }
}
