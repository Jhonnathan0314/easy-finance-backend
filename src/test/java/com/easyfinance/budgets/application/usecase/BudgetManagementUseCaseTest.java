package com.easyfinance.budgets.application.usecase;

import com.easyfinance.accounts.application.port.out.AccountParticipantRepositoryPort;
import com.easyfinance.accounts.application.port.out.AccountRepositoryPort;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.Account;
import com.easyfinance.accounts.domain.model.AccountParticipant;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.accounts.domain.model.AccountParticipantStatus;
import com.easyfinance.accounts.domain.model.AccountStatus;
import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.command.ApplySubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.CreateAnnualBudgetCommand;
import com.easyfinance.budgets.application.command.CreateAnnualSubBudgetBaseCommand;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.command.CreateManualDebtBudgetPlanCommand;
import com.easyfinance.budgets.application.command.CreateSubBudgetCommand;
import com.easyfinance.budgets.application.command.DuplicateBudgetCommand;
import com.easyfinance.budgets.application.command.PreviewSubBudgetForwardCommand;
import com.easyfinance.budgets.application.command.SubBudgetForwardAction;
import com.easyfinance.budgets.application.command.UpdateSubBudgetCommand;
import com.easyfinance.budgets.application.command.UpsertBudgetCommand;
import com.easyfinance.budgets.application.port.out.BudgetImpactRepositoryPort;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.application.port.out.BudgetRepositoryPort;
import com.easyfinance.budgets.application.port.out.SubBudgetRepositoryPort;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthPlan;
import com.easyfinance.budgets.application.response.SubBudgetForwardMonthStatus;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.budgets.domain.model.BudgetImpact;
import com.easyfinance.budgets.domain.model.BudgetImpactStatus;
import com.easyfinance.budgets.domain.model.BudgetStatus;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import com.easyfinance.budgets.domain.model.SubBudget;
import com.easyfinance.budgets.domain.model.SubBudgetSourceType;
import com.easyfinance.budgets.domain.model.SubBudgetStatus;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.validation.CategoryValidationView;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BudgetManagementUseCaseTest {

    private final CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
    private final AccountRepositoryPort accountRepository = mock(AccountRepositoryPort.class);
    private final AccountParticipantRepositoryPort accountParticipantRepository = mock(AccountParticipantRepositoryPort.class);
    private final CatalogValidationPort catalogValidationPort = mock(CatalogValidationPort.class);
    private final BudgetRepositoryPort budgetRepository = mock(BudgetRepositoryPort.class);
    private final SubBudgetRepositoryPort subBudgetRepository = mock(SubBudgetRepositoryPort.class);
    private final BudgetImpactRepositoryPort impactRepository = mock(BudgetImpactRepositoryPort.class);
    private final BudgetExpenseExecutionQueryPort expenseExecutionQueryPort = mock(BudgetExpenseExecutionQueryPort.class);
    private final AccountAuthorizationService authorizationService = new AccountAuthorizationService(accountRepository, accountParticipantRepository);
    private final AssignedParticipantValidator assignedParticipantValidator = new AssignedParticipantValidator(accountParticipantRepository);
    private final BudgetManagementUseCase useCase = new BudgetManagementUseCase(currentUserProvider, authorizationService, assignedParticipantValidator, catalogValidationPort, budgetRepository, subBudgetRepository, impactRepository, expenseExecutionQueryPort, new com.easyfinance.periods.application.service.PeriodResolutionService(mock(com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.class), new com.easyfinance.shared.application.BusinessClock()));

    @BeforeEach
    void setUp() {
        when(currentUserProvider.currentUser()).thenReturn(Optional.of(new CurrentUser(1L, 10L, "user@example.com", Set.of("USER"), true)));
    }

    @Test
    void adminCreatesBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.empty());
        when(budgetRepository.save(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 50L));

        var response = useCase.upsertBudget(new UpsertBudgetCommand(1L, 2026, 5, "May", null));

        assertThat(response.id()).isEqualTo(50L);
        assertThat(response.status()).isEqualTo("ACTIVE");
    }

    @Test
    void memberCannotCreateBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);

        assertThatThrownBy(() -> useCase.upsertBudget(new UpsertBudgetCommand(1L, 2026, 5, "May", null)))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void rejectsOverlappingDescendantScopeBeforeSaving() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(budget));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L))
                .thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.existsActiveOverlappingCategory(1L, 50L, null, 7L, CategoryBudgetScope.DESCENDANTS, null))
                .thenReturn(true);

        assertThatThrownBy(() -> useCase.createSubBudget(new CreateSubBudgetCommand(
                1L, 50L, 7L, null, "Food", Money.cop(new BigDecimal("100000")), CategoryBudgetScope.DESCENDANTS)))
                .isInstanceOf(ConflictException.class);
        verify(subBudgetRepository, org.mockito.Mockito.never()).save(any(SubBudget.class));
    }

    @Test
    void archivedAccountBlocksBudgetWrites() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ARCHIVED);

        assertThatThrownBy(() -> useCase.upsertBudget(new UpsertBudgetCommand(1L, 2026, 5, "May", null)))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void adminDuplicatesBudgetWithActiveManualSubBudgetsOnly() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        Budget source = persistedBudget(Budget.create(1L, 2026, 5, "Casa"), 50L);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(source));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 6)).thenReturn(Optional.empty());
        when(budgetRepository.save(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 60L));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(
                SubBudget.restore(70L, 1L, 50L, 7L, null, "Food", Money.cop(new BigDecimal("100000")), Money.cop(new BigDecimal("45000")), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now()),
                SubBudget.restore(71L, 1L, 50L, 8L, 5L, "Debt: Laptop", Money.cop(new BigDecimal("200000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now()),
                SubBudget.restore(72L, 1L, 50L, 9L, null, "Inactive", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.INACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now())
        ));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 80L));

        var response = useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null));

        assertThat(response.budget().id()).isEqualTo(60L);
        assertThat(response.budget().name()).isEqualTo("Casa");
        assertThat(response.budget().status()).isEqualTo("ACTIVE");
        assertThat(response.subBudgets()).singleElement().satisfies(subBudget -> {
            assertThat(subBudget.budgetId()).isEqualTo(60L);
            assertThat(subBudget.categoryId()).isEqualTo(7L);
            assertThat(subBudget.name()).isEqualTo("Food");
            assertThat(subBudget.plannedAmount()).isEqualByComparingTo("100000.00");
            assertThat(subBudget.spentAmount()).isEqualByComparingTo("0.00");
            assertThat(subBudget.status()).isEqualTo("ACTIVE");
            assertThat(subBudget.sourceType()).isEqualTo("MANUAL");
        });
        assertThat(response.impacts()).isEmpty();
        verify(subBudgetRepository).save(org.mockito.ArgumentMatchers.argThat(subBudget ->
                subBudget.budgetId().equals(60L)
                        && subBudget.sourceType() == SubBudgetSourceType.MANUAL
                        && subBudget.status() == SubBudgetStatus.ACTIVE
                        && subBudget.spentAmount().isZero()));
        verifyNoInteractions(impactRepository);
    }

    @Test
    void duplicateBudgetUsesProvidedName() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        Budget source = persistedBudget(Budget.create(1L, 2026, 5, "Casa"), 50L);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(source));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 6)).thenReturn(Optional.empty());
        when(budgetRepository.save(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 60L));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());

        var response = useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, "Casa Junio"));

        assertThat(response.budget().name()).isEqualTo("Casa Junio");
    }

    @Test
    void duplicateBudgetFailsWhenTargetAlreadyExists() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 6)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 6, "June"), 60L)));

        assertThatThrownBy(() -> useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_TARGET_ALREADY_EXISTS"));
    }

    @Test
    void duplicateBudgetFailsWhenSourceDoesNotExist() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null)))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_NOT_FOUND"));
    }

    @Test
    void memberCannotDuplicateBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);

        assertThatThrownBy(() -> useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null)))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void archivedAccountBlocksBudgetDuplicate() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ARCHIVED);

        assertThatThrownBy(() -> useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null)))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void adminCreatesAnnualBudgetWithTwelveMonthsAndBaseSubBudgets() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        for (int month = 1; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(budgetRepository.save(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 100L + invocation.<Budget>getArgument(0).month()));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 200L + invocation.<SubBudget>getArgument(0).budgetId()));

        var response = useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L,
                2026,
                "Presupuesto 2026",
                null,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", 7L, Money.cop(new BigDecimal("800000"))))
        ));

        assertThat(response.year()).isEqualTo(2026);
        assertThat(response.createdBudgets()).hasSize(12);
        assertThat(response.createdBudgets().getFirst().month()).isEqualTo(1);
        assertThat(response.createdBudgets().getLast().month()).isEqualTo(12);
        verify(subBudgetRepository, times(12)).save(org.mockito.ArgumentMatchers.argThat(subBudget ->
                subBudget.sourceType() == SubBudgetSourceType.MANUAL
                        && subBudget.status() == SubBudgetStatus.ACTIVE
                        && subBudget.name().equals("Mercado")));
    }

    @Test
    void annualBudgetReusesExistingMonthsAndCreatesOnlyMissingOnes() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        for (int month = 1; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month))
                    .thenReturn(month == 2 ? Optional.of(persistedBudget(Budget.create(1L, 2026, 2, "Feb"), 20L)) : Optional.empty());
        }
        when(budgetRepository.save(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 100L + invocation.<Budget>getArgument(0).month()));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 200L + invocation.<SubBudget>getArgument(0).budgetId()));

        var response = useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L, 2026, "Presupuesto 2026", BudgetStatus.ACTIVE,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", 7L, Money.cop(new BigDecimal("800000"))))
        ));

        assertThat(response.createdMonthCount()).isEqualTo(11);
        assertThat(response.reusedMonthCount()).isEqualTo(1);
        assertThat(response.createdBudgets()).hasSize(11);
        assertThat(response.message()).contains("11 meses creados y 1 reutilizados");
        verify(budgetRepository, times(11)).save(any(Budget.class));
        verify(subBudgetRepository, times(12)).save(any(SubBudget.class));
    }

    @Test
    void annualBudgetIsIdempotentAndPreservesExistingManualAmounts() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        for (int month = 1; month <= 12; month++) {
            Budget budget = persistedBudget(Budget.create(1L, 2027, month, "Presupuesto 2027"), 100L + month);
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2027, month)).thenReturn(Optional.of(budget));
            when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, budget.id(), 7L, null, "Mercado"))
                    .thenReturn(Optional.of(persistedSubBudget(SubBudget.createManual(1L, budget.id(), 7L, "Mercado", Money.cop(new BigDecimal("123456"))), 500L + month)));
        }

        var response = useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L, 2027, "Presupuesto 2027", BudgetStatus.ACTIVE,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", 7L, Money.cop(new BigDecimal("800000"))))
        ));

        assertThat(response.createdMonthCount()).isZero();
        assertThat(response.reusedMonthCount()).isEqualTo(12);
        assertThat(response.preservedSubBudgetCount()).isEqualTo(12);
        assertThat(response.preservedSubBudgetDifferentAmountCount()).isEqualTo(12);
        assertThat(response.message()).contains("12 con importe diferente al solicitado");
        verify(budgetRepository, times(0)).save(any(Budget.class));
        verify(subBudgetRepository, times(0)).save(any(SubBudget.class));
    }

    @Test
    void annualBudgetValidatesInactiveCategory() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        for (int month = 1; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.INACTIVE)));

        assertThatThrownBy(() -> useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L,
                2026,
                "Presupuesto 2026",
                null,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", 7L, Money.cop(new BigDecimal("800000"))))
        ))).isInstanceOfSatisfying(BusinessRuleViolationException.class, ex ->
                assertThat(ex.code()).isEqualTo("CATEGORY_INACTIVE"));
    }

    @Test
    void annualBudgetFailsWhenCategoryDoesNotBelongToAccount() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        for (int month = 1; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }
        when(catalogValidationPort.findCategoryForValidation(1L, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L,
                2026,
                "Presupuesto 2026",
                null,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", 99L, Money.cop(new BigDecimal("800000"))))
        ))).isInstanceOfSatisfying(NotFoundException.class, ex ->
                assertThat(ex.code()).isEqualTo("CATEGORY_NOT_FOUND"));
    }

    @Test
    void annualBudgetFailsWhenPlannedAmountIsNotPositive() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        for (int month = 1; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }

        assertThatThrownBy(() -> useCase.createAnnualBudget(new CreateAnnualBudgetCommand(
                1L,
                2026,
                "Presupuesto 2026",
                null,
                List.of(new CreateAnnualSubBudgetBaseCommand("Mercado", null, Money.cop(BigDecimal.ZERO)))
        ))).isInstanceOfSatisfying(BusinessRuleViolationException.class, ex ->
                assertThat(ex.code()).isEqualTo("PLANNED_AMOUNT_INVALID"));
    }

    @Test
    void duplicateBudgetDoesNotReadSourceFromAnotherAccount() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.duplicateBudget(new DuplicateBudgetCommand(1L, 2026, 5, 2026, 6, null)))
                .isInstanceOfSatisfying(NotFoundException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_NOT_FOUND"));
        verify(budgetRepository).findByAccountIdAndYearAndMonth(1L, 2026, 5);
    }

    @Test
    void adminCreatesManualSubBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 70L));

        var response = useCase.createSubBudget(new CreateSubBudgetCommand(1L, 50L, 7L, null, "Food", Money.cop(new BigDecimal("100000"))));

        assertThat(response.sourceType()).isEqualTo("MANUAL");
        assertThat(response.spentAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void adminCreatesManualSubBudgetAssignedToParticipant() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        givenAssignedParticipant(20L, AccountParticipantStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 70L));

        var response = useCase.createSubBudget(new CreateSubBudgetCommand(1L, 50L, 7L, 20L, "Food", Money.cop(new BigDecimal("100000"))));

        assertThat(response.participantId()).isEqualTo(20L);
        verify(subBudgetRepository).save(org.mockito.ArgumentMatchers.argThat(subBudget -> subBudget.participantId().equals(20L)));
    }

    @Test
    void allowsDifferentManualConceptsForSameCategoryAndParticipant() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        givenAssignedParticipant(20L, AccountParticipantStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2027, 1, "Enero"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 16L)).thenReturn(Optional.of(new CategoryValidationView(16L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 70L));

        useCase.createSubBudget(new CreateSubBudgetCommand(1L, 50L, 16L, 20L, " Medicamentos ", Money.cop(new BigDecimal("100000")), CategoryBudgetScope.EXACT));
        useCase.createSubBudget(new CreateSubBudgetCommand(1L, 50L, 16L, 20L, "Terapias Mary", Money.cop(new BigDecimal("500000")), CategoryBudgetScope.DESCENDANTS));

        verify(subBudgetRepository, times(2)).save(any(SubBudget.class));
    }

    @Test
    void rejectsNormalizedDuplicateManualConcept() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2027, 1, "Enero"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 16L)).thenReturn(Optional.of(new CategoryValidationView(16L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 50L, 16L, null, "medicamentos mary"))
                .thenReturn(Optional.of(persistedSubBudget(SubBudget.createManual(1L, 50L, 16L, null, "Medicamentos Mary", Money.cop(new BigDecimal("100000"))), 1881L)));

        assertThatThrownBy(() -> useCase.createSubBudget(new CreateSubBudgetCommand(1L, 50L, 16L, null, "  medicamentos mary  ", Money.cop(new BigDecimal("120000")), CategoryBudgetScope.EXACT)))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("BUDGET_SUB_BUDGET_DUPLICATE"));
        verify(subBudgetRepository, org.mockito.Mockito.never()).save(any(SubBudget.class));
    }

    @Test
    void adminUpdatesManualSubBudgetParticipantAssignment() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        givenAssignedParticipant(20L, AccountParticipantStatus.ACTIVE);
        SubBudget existing = SubBudget.restore(70L, 1L, 50L, 7L, null, null, "Food", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(subBudgetRepository.findByAccountIdAndBudgetIdAndId(1L, 50L, 70L)).thenReturn(Optional.of(existing));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 70L));

        var response = useCase.updateSubBudget(new UpdateSubBudgetCommand(1L, 50L, 70L, 7L, 20L, "Food", Money.cop(new BigDecimal("120000"))));

        assertThat(response.participantId()).isEqualTo(20L);
        assertThat(response.plannedAmount()).isEqualByComparingTo("120000.00");
    }

    @Test
    void previewCreateForwardDetectsExistingUpdateAndDivergentMonths() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        for (int month = 6; month <= 9; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, month, "M" + month), 45L + month)));
        }
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 10)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 10, "M10").update(null, BudgetStatus.CLOSED), 55L)));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 11)).thenReturn(Optional.empty());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 12)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 12, "M12"), 57L)));
        SubBudget matchingExisting = SubBudget.restore(80L, 1L, 51L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        SubBudget divergentExisting = SubBudget.restore(81L, 1L, 52L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("70000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 51L, 7L, null, "Mercado")).thenReturn(Optional.of(matchingExisting));
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 52L, 7L, null, "Mercado")).thenReturn(Optional.of(divergentExisting));

        var plan = useCase.previewSubBudgetForward(new PreviewSubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.CREATE, null, 7L, null, "Mercado", Money.cop(new BigDecimal("50000"))));

        Map<Integer, SubBudgetForwardMonthPlan> byMonth = plan.months().stream().collect(java.util.stream.Collectors.toMap(SubBudgetForwardMonthPlan::month, m -> m));
        assertThat(byMonth).hasSize(8);
        assertThat(byMonth.get(5).status()).isEqualTo(SubBudgetForwardMonthStatus.WILL_CREATE);
        assertThat(byMonth.get(6).status()).isEqualTo(SubBudgetForwardMonthStatus.WILL_UPDATE);
        assertThat(byMonth.get(7).status()).isEqualTo(SubBudgetForwardMonthStatus.DIVERGES);
        assertThat(byMonth.get(7).currentPlannedAmount()).isEqualByComparingTo("70000.00");
        assertThat(byMonth.get(8).status()).isEqualTo(SubBudgetForwardMonthStatus.WILL_CREATE);
        assertThat(byMonth.get(9).status()).isEqualTo(SubBudgetForwardMonthStatus.WILL_CREATE);
        assertThat(byMonth.get(10).status()).isEqualTo(SubBudgetForwardMonthStatus.SKIPPED_CLOSED);
        assertThat(byMonth.get(11).status()).isEqualTo(SubBudgetForwardMonthStatus.SKIPPED_NO_BUDGET);
        assertThat(byMonth.get(12).status()).isEqualTo(SubBudgetForwardMonthStatus.WILL_CREATE);
    }

    @Test
    void applyCreateForwardOnlyTouchesSelectedMonthsAndSharesGroupId() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        for (int month = 6; month <= 8; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, month, "M" + month), 45L + month)));
        }
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 9)).thenReturn(Optional.empty());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 10)).thenReturn(Optional.empty());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 11)).thenReturn(Optional.empty());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 12)).thenReturn(Optional.empty());
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 900L + invocation.<SubBudget>getArgument(0).budgetId()));

        var response = useCase.applySubBudgetForward(new ApplySubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.CREATE, null, 7L, null, "Mercado", Money.cop(new BigDecimal("50000")), List.of(6, 7)));

        ArgumentCaptor<SubBudget> savedCaptor = ArgumentCaptor.forClass(SubBudget.class);
        verify(subBudgetRepository, times(3)).save(savedCaptor.capture());
        List<SubBudget> saved = savedCaptor.getAllValues();
        assertThat(saved).extracting(SubBudget::budgetId).containsExactlyInAnyOrder(50L, 51L, 52L);
        assertThat(saved).extracting(SubBudget::recurringGroupId).doesNotContainNull();
        assertThat(saved.stream().map(SubBudget::recurringGroupId).distinct()).hasSize(1);

        assertThat(response.months().stream().filter(m -> m.month() == 8).findFirst().orElseThrow().outcome()).isEqualTo("SKIPPED");
        assertThat(response.months().stream().filter(m -> m.month() == 8).findFirst().orElseThrow().reason()).isEqualTo("NOT_SELECTED");
    }

    @Test
    void applyUpdateForwardAdoptsLegacyMatchIntoNewGroup() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        SubBudget source = SubBudget.restore(70L, 1L, 50L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(subBudgetRepository.findByAccountIdAndBudgetIdAndId(1L, 50L, 70L)).thenReturn(Optional.of(source));
        when(catalogValidationPort.findCategoryForValidation(1L, 7L)).thenReturn(Optional.of(new CategoryValidationView(7L, 1L, CategoryType.EXPENSE, CatalogStatus.ACTIVE)));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 6)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 6, "June"), 51L)));
        for (int month = 7; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }
        SubBudget legacyMatch = SubBudget.restore(80L, 1L, 51L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 51L, 7L, null, "Mercado")).thenReturn(Optional.of(legacyMatch));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.applySubBudgetForward(new ApplySubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.UPDATE, 70L, 7L, null, "Mercado", Money.cop(new BigDecimal("60000")), List.of(6)));

        ArgumentCaptor<SubBudget> savedCaptor = ArgumentCaptor.forClass(SubBudget.class);
        verify(subBudgetRepository, times(2)).save(savedCaptor.capture());
        List<SubBudget> saved = savedCaptor.getAllValues();
        assertThat(saved).extracting(SubBudget::id).containsExactlyInAnyOrder(70L, 80L);
        assertThat(saved).allMatch(subBudget -> subBudget.plannedAmount().amount().compareTo(new BigDecimal("60000")) == 0);
        assertThat(saved).extracting(SubBudget::recurringGroupId).doesNotContainNull();
        assertThat(saved.stream().map(SubBudget::recurringGroupId).distinct()).hasSize(1);
    }

    @Test
    void applyDeleteForwardDeactivatesMatchesAndSkipsMonthsWithNoChange() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        SubBudget source = SubBudget.restore(70L, 1L, 50L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(subBudgetRepository.findByAccountIdAndBudgetIdAndId(1L, 50L, 70L)).thenReturn(Optional.of(source));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 6)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 6, "June"), 51L)));
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 7)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 7, "July"), 52L)));
        for (int month = 8; month <= 12; month++) {
            when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, month)).thenReturn(Optional.empty());
        }
        SubBudget matchInJune = SubBudget.restore(80L, 1L, 51L, 7L, null, null, "Mercado", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 51L, 7L, null, "Mercado")).thenReturn(Optional.of(matchInJune));
        when(subBudgetRepository.findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(1L, 52L, 7L, null, "Mercado")).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var response = useCase.applySubBudgetForward(new ApplySubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.DELETE, 70L, null, null, null, null, List.of(6, 7)));

        ArgumentCaptor<SubBudget> savedCaptor = ArgumentCaptor.forClass(SubBudget.class);
        verify(subBudgetRepository, times(2)).save(savedCaptor.capture());
        assertThat(savedCaptor.getAllValues()).extracting(SubBudget::id).containsExactlyInAnyOrder(70L, 80L);
        assertThat(savedCaptor.getAllValues()).allMatch(subBudget -> subBudget.status() == SubBudgetStatus.INACTIVE);
        assertThat(response.months().stream().filter(m -> m.month() == 7).findFirst().orElseThrow().outcome()).isEqualTo("SKIPPED");
        assertThat(response.months().stream().filter(m -> m.month() == 7).findFirst().orElseThrow().reason()).isEqualTo("NO_CHANGE");
    }

    @Test
    void forwardActionsRejectDebtDerivedSourceSubBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_ADMIN, AccountStatus.ACTIVE);
        SubBudget derived = SubBudget.restore(70L, 1L, 50L, 7L, null, 5L, "Debt: Laptop", Money.cop(new BigDecimal("50000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndId(1L, 50L)).thenReturn(Optional.of(persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L)));
        when(subBudgetRepository.findByAccountIdAndBudgetIdAndId(1L, 50L, 70L)).thenReturn(Optional.of(derived));

        assertThatThrownBy(() -> useCase.previewSubBudgetForward(new PreviewSubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.DELETE, 70L, null, null, null, null)))
                .isInstanceOfSatisfying(BusinessRuleViolationException.class, ex -> assertThat(ex.code()).isEqualTo("SUB_BUDGET_SOURCE_NOT_EDITABLE"));
    }

    @Test
    void memberCannotPreviewOrApplyForward() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);

        assertThatThrownBy(() -> useCase.previewSubBudgetForward(new PreviewSubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.CREATE, null, 7L, null, "Mercado", Money.cop(new BigDecimal("50000")))))
                .isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> useCase.applySubBudgetForward(new ApplySubBudgetForwardCommand(1L, 50L, SubBudgetForwardAction.CREATE, null, 7L, null, "Mercado", Money.cop(new BigDecimal("50000")), List.of())))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void budgetDetailUsesManualExpenseExecutionForManualSubBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget food = SubBudget.restore(70L, 1L, 50L, 7L, null, "Food", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(food));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());
        when(expenseExecutionQueryPort.sumManualExecutionByCategory(1L, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), List.of(7L)))
                .thenReturn(Map.of(7L, new BigDecimal("45000.00")));

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets()).singleElement().satisfies(subBudget ->
                assertThat(subBudget.spentAmount()).isEqualByComparingTo("45000.00"));
    }

    @Test
    void budgetDetailUsesParticipantExecutionForAssignedManualSubBudget() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget food = SubBudget.restore(70L, 1L, 50L, 7L, 20L, null, "Food", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        BudgetExpenseExecutionQueryPort.CategoryParticipantKey key = new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(7L, 20L);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(food));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());
        when(expenseExecutionQueryPort.sumManualExecutionByCategoryAndParticipant(1L, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), List.of(key)))
                .thenReturn(Map.of(key, new BigDecimal("25000.00")));

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets()).singleElement().satisfies(subBudget -> {
            assertThat(subBudget.participantId()).isEqualTo(20L);
            assertThat(subBudget.spentAmount()).isEqualByComparingTo("25000.00");
        });
    }

    @Test
    void budgetDetailDoesNotAssignManualExecutionToSubBudgetWithoutCategory() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget uncategorized = SubBudget.restore(70L, 1L, 50L, null, null, "General", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(uncategorized));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets()).singleElement().satisfies(subBudget ->
                assertThat(subBudget.spentAmount()).isEqualByComparingTo("0.00"));
        verifyNoInteractions(expenseExecutionQueryPort);
    }

    @Test
    void budgetDetailKeepsDebtDerivedExecutionFromImpacts() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget debt = SubBudget.restore(71L, 1L, 50L, 7L, 5L, "Debt", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        BudgetImpact impact = BudgetImpact.restore(80L, 1L, 50L, 71L, 5L, 9L, 2026, 5, Money.cop(new BigDecimal("100000")), Money.cop(new BigDecimal("60000")), BudgetImpactStatus.ACTIVE, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(debt));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(impact));

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets()).singleElement().satisfies(subBudget ->
                assertThat(subBudget.spentAmount()).isEqualByComparingTo("60000.00"));
    }

    @Test
    void budgetDetailDistributesManualExecutionForDuplicatedCategoryWithoutDuplicatingTotal() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget first = SubBudget.restore(70L, 1L, 50L, 7L, null, "Food", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        SubBudget second = SubBudget.restore(71L, 1L, 50L, 7L, null, "Market", Money.cop(new BigDecimal("300000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, Instant.now(), Instant.now());
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(first, second));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());
        when(expenseExecutionQueryPort.sumManualExecutionByCategory(1L, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), List.of(7L)))
                .thenReturn(Map.of(7L, new BigDecimal("80000.00")));

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets()).extracting("spentAmount")
                .containsExactly(new BigDecimal("20000.00"), new BigDecimal("60000.00"));
        assertThat(response.subBudgets().stream().map(subBudget -> subBudget.spentAmount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("80000.00");
    }

    @Test
    void budgetDetailDistributesExecutionOnceAcrossExactAndDescendantConcepts() {
        givenAccess(AccountParticipantRole.ACCOUNT_MEMBER, AccountStatus.ACTIVE);
        Budget budget = persistedBudget(Budget.create(1L, 2026, 5, "May"), 50L);
        SubBudget exact = SubBudget.restore(70L, 1L, 50L, 7L, 20L, null, "Medicamentos", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, null, CategoryBudgetScope.EXACT, Instant.now(), Instant.now());
        SubBudget descendants = SubBudget.restore(71L, 1L, 50L, 7L, 20L, null, "Terapias", Money.cop(new BigDecimal("500000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.MANUAL, null, CategoryBudgetScope.DESCENDANTS, Instant.now(), Instant.now());
        BudgetExpenseExecutionQueryPort.CategoryParticipantKey key = new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(7L, 20L);
        when(budgetRepository.findByAccountIdAndYearAndMonth(1L, 2026, 5)).thenReturn(Optional.of(budget));
        when(subBudgetRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of(exact, descendants));
        when(impactRepository.findByAccountIdAndBudgetId(1L, 50L)).thenReturn(List.of());
        when(expenseExecutionQueryPort.sumManualExecutionByCategoryParticipantScope(1L, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31), List.of(
                new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(7L, 20L, CategoryBudgetScope.EXACT),
                new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(7L, 20L, CategoryBudgetScope.DESCENDANTS))))
                .thenReturn(Map.of(key, new BigDecimal("680000.00")));

        var response = useCase.getBudget(1L, 2026, 5);

        assertThat(response.subBudgets().stream().map(subBudget -> subBudget.spentAmount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("680000.00");
    }

    @Test
    void createsMonthlyImpactsForInstallmentDebt() {
        when(budgetRepository.getOrCreate(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 100L));
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 200L));
        Map<String, BudgetImpact> stored = new HashMap<>();
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.getArgument(1) + ":" + invocation.getArgument(2) + ":" + invocation.getArgument(3))));
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> {
            BudgetImpact impact = invocation.getArgument(0);
            stored.put(impact.debtId() + ":" + impact.periodYear() + ":" + impact.periodMonth(), impact);
            return impact;
        });

        useCase.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(1L, 5L, 9L, 7L, 10L, "Laptop", Money.cop(new BigDecimal("300000")), 3, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 1, 31)));

        verify(impactRepository).findByAccountIdAndDebtIdAndPeriod(1L, 5L, 2026, 1);
        verify(impactRepository).findByAccountIdAndDebtIdAndPeriod(1L, 5L, 2026, 2);
        verify(impactRepository).findByAccountIdAndDebtIdAndPeriod(1L, 5L, 2026, 3);
        verify(subBudgetRepository, times(3)).save(org.mockito.ArgumentMatchers.argThat(subBudget ->
                subBudget.sourceType() == SubBudgetSourceType.DEBT_DERIVED && subBudget.participantId().equals(10L)));
    }

    @Test
    void createsManualDebtPlanAcrossMissingBudgets() {
        when(budgetRepository.getOrCreate(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 300L));
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 400L));
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var command = new CreateManualDebtBudgetPlanCommand(1L, 77L, 10L, "Hipoteca", 2,
                Money.cop(new BigDecimal("1000")), LocalDate.of(2027, 1, 15));
        useCase.createImpactsForManualDebt(command);

        verify(impactRepository, times(2)).findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any());
        verify(impactRepository, times(2)).save(any(BudgetImpact.class));
    }

    @Test
    void reactivatingManualDebtKeepsOriginalScheduleAndOnlyCreatesRemainingImpacts() {
        when(budgetRepository.getOrCreate(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 500L));
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 600L));
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.createImpactsForManualDebt(new CreateManualDebtBudgetPlanCommand(
                1L, 77L, 10L, "Hipoteca", null, 6, Money.cop(new BigDecimal("1000")),
                LocalDate.of(2026, 10, 15), LocalDate.of(2026, 12, 15)));

        verify(impactRepository, times(4)).save(any(BudgetImpact.class));
        verify(impactRepository).findByAccountIdAndDebtIdAndPeriod(1L, 77L, 2026, 12);
        verify(impactRepository).findByAccountIdAndDebtIdAndPeriod(1L, 77L, 2027, 1);
    }

    @Test
    void reactivationReusesInactiveDerivedSubBudgetAndDoesNotDuplicateIt() {
        Budget budget = persistedBudget(Budget.create(1L, 2026, 12, "December"), 500L);
        SubBudget inactive = SubBudget.restore(600L, 1L, 500L, 7L, 10L, 77L, "Debt: Hipoteca",
                Money.cop(new BigDecimal("1000")), Money.zeroCop(), SubBudgetStatus.INACTIVE,
                SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        when(budgetRepository.getOrCreate(any(Budget.class))).thenReturn(budget);
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(1L, 500L, 77L)).thenReturn(Optional.of(inactive));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(1L, 77L, 2026, 12)).thenReturn(Optional.of(
                BudgetImpact.restore(700L, 1L, 500L, 600L, 77L, null, 2026, 12, Money.cop(new BigDecimal("1000")), Money.zeroCop(),
                        BudgetImpactStatus.CANCELLED, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now())));
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.createImpactsForManualDebt(new CreateManualDebtBudgetPlanCommand(
                1L, 77L, 10L, "Hipoteca", 7L, 1, Money.cop(new BigDecimal("1000")), LocalDate.of(2026, 12, 15), null));

        verify(subBudgetRepository).save(org.mockito.ArgumentMatchers.argThat(sub -> sub.id().equals(600L) && sub.status() == SubBudgetStatus.ACTIVE));
        verify(subBudgetRepository, times(1)).save(any(SubBudget.class));
        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.subBudgetId().equals(600L)));
    }

    @Test
    void createsMonthlyImpactsThatTotalFinancedDebtAmount() {
        when(budgetRepository.getOrCreate(any(Budget.class))).thenAnswer(invocation -> persistedBudget(invocation.getArgument(0), 100L));
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), 200L));
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(1L, 5L, 9L, 7L, 10L, "Advance", Money.cop(new BigDecimal("1200000")), 12, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 1, 1)));

        ArgumentCaptor<BudgetImpact> impactCaptor = ArgumentCaptor.forClass(BudgetImpact.class);
        verify(impactRepository, times(12)).save(impactCaptor.capture());
        BigDecimal impactTotal = impactCaptor.getAllValues().stream()
                .map(impact -> impact.expectedAmount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(impactTotal).isEqualByComparingTo("1200000.00");
    }

    @Test
    void sameDebtNameCreatesDistinctDerivedSubBudgetsByDebtId() {
        when(budgetRepository.getOrCreate(any(Budget.class)))
                .thenReturn(persistedBudget(Budget.create(1L, 2026, 5, "May"), 100L));
        when(subBudgetRepository.findDebtDerivedByAccountIdAndBudgetIdAndDebtId(any(), any(), any())).thenReturn(Optional.empty());
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> persistedSubBudget(invocation.getArgument(0), invocation.<SubBudget>getArgument(0).debtId() + 1000));
        when(impactRepository.findByAccountIdAndDebtIdAndPeriod(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(1L, 5L, 9L, 7L, 10L, "Laptop", Money.cop(new BigDecimal("100000")), 1, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 5, 1)));
        useCase.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(1L, 6L, 10L, 7L, 10L, "Laptop", Money.cop(new BigDecimal("100000")), 1, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 5, 1)));

        verify(subBudgetRepository).findDebtDerivedByAccountIdAndBudgetIdAndDebtId(1L, 100L, 5L);
        verify(subBudgetRepository).findDebtDerivedByAccountIdAndBudgetIdAndDebtId(1L, 100L, 6L);
        verify(subBudgetRepository, times(2)).save(org.mockito.ArgumentMatchers.argThat(subBudget ->
                subBudget.sourceType() == com.easyfinance.budgets.domain.model.SubBudgetSourceType.DEBT_DERIVED
                        && (subBudget.debtId().equals(5L) || subBudget.debtId().equals(6L))));
        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.debtId().equals(5L) && impact.subBudgetId().equals(1005L)));
        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.debtId().equals(6L) && impact.subBudgetId().equals(1006L)));
    }

    @Test
    void installmentDebtTotalMismatchFails() {
        assertThatThrownBy(() -> useCase.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(1L, 5L, 9L, 7L, 10L, "Laptop", Money.cop(new BigDecimal("300001")), 3, Money.cop(new BigDecimal("100000")), LocalDate.of(2026, 1, 1))))
                .hasMessage("Installment amount multiplied by installment count must match financed debt total amount.");
    }

    @Test
    void paymentIsDistributedChronologically() {
        BudgetImpact january = impact(1L, 2026, 1, new BigDecimal("100000"), BigDecimal.ZERO);
        BudgetImpact february = impact(2L, 2026, 2, new BigDecimal("100000"), BigDecimal.ZERO);
        when(impactRepository.findActiveByAccountIdAndDebtIdOrderByPeriod(1L, 5L)).thenReturn(List.of(january, february));
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.applyDebtPaymentToImpacts(new ApplyDebtPaymentImpactCommand(1L, 5L, Money.cop(new BigDecimal("150000")), false, LocalDate.of(2026, 2, 1)));

        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.id().equals(1L) && impact.status() == BudgetImpactStatus.PAID));
        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.id().equals(2L) && impact.paidAmount().amount().compareTo(new BigDecimal("50000.00")) == 0));
    }

    @Test
    void earlyFullSettlementCancelsImpactsAfterTheSettlementMonthEvenIfThatMonthAlreadyElapsed() {
        // Debt settled with a lump-sum payment on 2026-07-01, but this runs well after that date
        // (e.g. today is 2026-09-14): impacts for August onward must still be cancelled even though
        // August itself is already in the past relative to "now".
        LocalDate settlementDate = LocalDate.of(2026, 7, 1);
        BudgetImpact settlementMonthImpact = BudgetImpact.restore(1L, 1L, 10L, 200L, 5L, 9L, 2026, 7, Money.cop(new BigDecimal("100000")), Money.zeroCop(), BudgetImpactStatus.ACTIVE, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
        BudgetImpact alreadyElapsedButUnreachedImpact = BudgetImpact.restore(2L, 1L, 11L, 201L, 5L, 9L, 2026, 8, Money.cop(new BigDecimal("100000")), Money.zeroCop(), BudgetImpactStatus.ACTIVE, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
        SubBudget settlementMonthSubBudget = SubBudget.restore(200L, 1L, 10L, 7L, 5L, "Debt: Laptop", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        SubBudget unreachedSubBudget = SubBudget.restore(201L, 1L, 11L, 7L, 5L, "Debt: Laptop", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        when(impactRepository.findActiveByAccountIdAndDebtIdOrderByPeriod(1L, 5L)).thenReturn(List.of(settlementMonthImpact, alreadyElapsedButUnreachedImpact));
        when(impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(1L, 5L)).thenReturn(List.of(settlementMonthImpact, alreadyElapsedButUnreachedImpact));
        when(subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(List.of(settlementMonthSubBudget, unreachedSubBudget));
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.applyDebtPaymentToImpacts(new ApplyDebtPaymentImpactCommand(1L, 5L, Money.cop(new BigDecimal("100000")), true, settlementDate));

        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.id().equals(1L) && impact.status() == BudgetImpactStatus.PAID));
        verify(impactRepository).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.id().equals(2L) && impact.status() == BudgetImpactStatus.CANCELLED));
        verify(subBudgetRepository, times(0)).save(org.mockito.ArgumentMatchers.argThat(subBudget -> subBudget.id().equals(200L)));
        verify(subBudgetRepository).save(org.mockito.ArgumentMatchers.argThat(subBudget -> subBudget.id().equals(201L) && subBudget.status() == SubBudgetStatus.INACTIVE));
    }

    @Test
    void cancelDebtBudgetArtifactsCancelsAllNonCancelledImpactsAndDeactivatesDerivedSubBudgets() {
        BudgetImpact activeImpact = BudgetImpact.restore(1L, 1L, 10L, 20L, 5L, 9L, 2026, 5, Money.cop(new BigDecimal("100000")), Money.zeroCop(), BudgetImpactStatus.ACTIVE, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
        BudgetImpact paidImpact = BudgetImpact.restore(2L, 1L, 11L, 21L, 5L, 9L, 2026, 6, Money.cop(new BigDecimal("100000")), Money.cop(new BigDecimal("100000")), BudgetImpactStatus.PAID, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
        SubBudget derivedOne = SubBudget.restore(100L, 1L, 10L, 7L, 5L, "Debt: Laptop", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        SubBudget derivedTwo = SubBudget.restore(101L, 1L, 11L, 7L, 5L, "Debt: Laptop", Money.cop(new BigDecimal("100000")), Money.zeroCop(), SubBudgetStatus.ACTIVE, SubBudgetSourceType.DEBT_DERIVED, Instant.now(), Instant.now());
        when(impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(1L, 5L)).thenReturn(List.of(activeImpact, paidImpact));
        when(subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(List.of(derivedOne, derivedTwo));
        when(impactRepository.save(any(BudgetImpact.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(subBudgetRepository.save(any(SubBudget.class))).thenAnswer(invocation -> invocation.getArgument(0));

        useCase.cancelActiveImpactsForDebt(1L, 5L);

        verify(impactRepository, times(2)).save(org.mockito.ArgumentMatchers.argThat(impact -> impact.status() == BudgetImpactStatus.CANCELLED));
        verify(subBudgetRepository, times(2)).save(org.mockito.ArgumentMatchers.argThat(subBudget ->
                subBudget.sourceType() == SubBudgetSourceType.DEBT_DERIVED && subBudget.status() == SubBudgetStatus.INACTIVE));
    }

    @Test
    void cancelDebtBudgetArtifactsDoesNotAffectManualSubBudgetsOrOtherDebt() {
        when(impactRepository.findNonCancelledByAccountIdAndDebtIdOrderByPeriod(1L, 5L)).thenReturn(List.of());
        when(subBudgetRepository.findDebtDerivedActiveByAccountIdAndDebtId(1L, 5L)).thenReturn(List.of());

        useCase.cancelActiveImpactsForDebt(1L, 5L);

        verify(impactRepository, times(0)).save(any(BudgetImpact.class));
        verify(subBudgetRepository, times(0)).save(any(SubBudget.class));
    }

    private void givenAccess(AccountParticipantRole role, AccountStatus accountStatus) {
        when(accountRepository.findById(1L)).thenReturn(Optional.of(Account.restore(1L, "Account", null, accountStatus, Instant.now(), Instant.now())));
        when(accountParticipantRepository.findByAccountIdAndParticipantId(1L, 10L))
                .thenReturn(Optional.of(AccountParticipant.restore(1L, 1L, 10L, role, AccountParticipantStatus.ACTIVE, Instant.now(), null, null)));
    }

    private void givenAssignedParticipant(Long participantId, AccountParticipantStatus status) {
        when(accountParticipantRepository.findByAccountIdAndParticipantId(1L, participantId))
                .thenReturn(Optional.of(AccountParticipant.restore(participantId, 1L, participantId, AccountParticipantRole.ACCOUNT_MEMBER, status, Instant.now(), null, null)));
    }

    private static Budget persistedBudget(Budget budget, Long id) {
        return Budget.restore(id, budget.accountId(), budget.year(), budget.month(), budget.name(), budget.status(), Instant.now(), Instant.now());
    }

    private static SubBudget persistedSubBudget(SubBudget subBudget, Long id) {
        return SubBudget.restore(id, subBudget.accountId(), subBudget.budgetId(), subBudget.categoryId(), subBudget.participantId(), subBudget.debtId(), subBudget.name(), subBudget.plannedAmount(), subBudget.spentAmount(), subBudget.status(), subBudget.sourceType(), Instant.now(), Instant.now());
    }

    private static BudgetImpact impact(Long id, Integer year, Integer month, BigDecimal expected, BigDecimal paid) {
        return BudgetImpact.restore(id, 1L, 10L, 20L, 5L, 9L, year, month, Money.cop(expected), Money.cop(paid), BudgetImpactStatus.ACTIVE, com.easyfinance.budgets.domain.model.BudgetImpactSourceType.DEBT_INSTALLMENT, Instant.now(), Instant.now());
    }
}
