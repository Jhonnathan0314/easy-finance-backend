package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.command.CreateManualDebtBudgetPlanCommand;
import com.easyfinance.budgets.application.command.CreateInterestOnlyBudgetPlanCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.debts.application.command.CreateInstallmentExpenseDebtCommand;
import com.easyfinance.debts.application.command.CreateManualDebtCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPort;
import com.easyfinance.debts.application.port.in.CreateInstallmentExpenseDebtPort;
import com.easyfinance.debts.application.port.in.CreateManualDebtPort;
import com.easyfinance.debts.application.port.in.GetDebtPort;
import com.easyfinance.debts.application.port.in.ListDebtsPort;
import com.easyfinance.debts.application.port.in.UpdateDebtBudgetPlanPort;
import com.easyfinance.debts.application.command.UpdateDebtBudgetPlanCommand;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.port.out.ExpenseOriginValidationPort;
import com.easyfinance.debts.application.query.ListDebtsQuery;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.PageResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtSourceType;
import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.debts.application.service.DebtCapitalMovementRecorder;
import com.easyfinance.debts.application.service.DebtResponseAssembler;
import com.easyfinance.debts.application.service.InterestOnlyConsistencyGuard;
import com.easyfinance.debts.domain.model.DebtCapitalMovement;
import com.easyfinance.debts.domain.model.DebtRepaymentMode;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import org.springframework.transaction.annotation.Transactional;
import com.easyfinance.shared.domain.Money;

@Service
public class DebtManagementUseCase implements
        CreateManualDebtPort,
        CreateInstallmentExpenseDebtPort,
        ListDebtsPort,
        GetDebtPort,
        CancelDebtPort,
        UpdateDebtBudgetPlanPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final ExpenseOriginValidationPort expenseOriginValidationPort;
    private final BudgetDebtImpactPort budgetDebtImpactPort;
    private final DebtRepositoryPort debtRepository;
    private final DebtPaymentRepositoryPort debtPaymentRepository;
    private final ExpenseReconciliationPort expenseReconciliationPort;
    private final DebtResponseAssembler debtResponseAssembler;
    private final DebtCapitalMovementRecorder capitalMovementRecorder;
    private final InterestOnlyConsistencyGuard consistencyGuard;
    @Autowired(required = false)
    private CatalogValidationPort catalogValidationPort;
    @Autowired(required = false)
    private PeriodResolutionService periodResolutionService;
    @Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;
    @Autowired(required = false)
    private AuditEventPort audit;

    /** Legacy constructor: scheduled debts only (no interest-only facts, no capital movements). */
    public DebtManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            ExpenseOriginValidationPort expenseOriginValidationPort,
            BudgetDebtImpactPort budgetDebtImpactPort,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort debtPaymentRepository,
            ExpenseReconciliationPort expenseReconciliationPort
    ) {
        this(currentUserProvider, accountAuthorizationService, assignedParticipantValidator, expenseOriginValidationPort,
                budgetDebtImpactPort, debtRepository, debtPaymentRepository, expenseReconciliationPort,
                new DebtResponseAssembler(null), null, new InterestOnlyConsistencyGuard(null));
    }

    @Autowired
    public DebtManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            ExpenseOriginValidationPort expenseOriginValidationPort,
            BudgetDebtImpactPort budgetDebtImpactPort,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort debtPaymentRepository,
            ExpenseReconciliationPort expenseReconciliationPort,
            DebtResponseAssembler debtResponseAssembler,
            DebtCapitalMovementRecorder capitalMovementRecorder,
            InterestOnlyConsistencyGuard consistencyGuard
    ) {
        this.consistencyGuard = consistencyGuard;
        this.debtResponseAssembler = debtResponseAssembler;
        this.capitalMovementRecorder = capitalMovementRecorder;
        this.expenseReconciliationPort = expenseReconciliationPort;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.expenseOriginValidationPort = expenseOriginValidationPort;
        this.budgetDebtImpactPort = budgetDebtImpactPort;
        this.debtRepository = debtRepository;
        this.debtPaymentRepository = debtPaymentRepository;
    }

    @Override
    @Transactional
    public DebtResponse createManualDebt(CreateManualDebtCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        if (command.repaymentMode() == DebtRepaymentMode.INTEREST_ONLY) {
            return createInterestOnlyDebt(command, currentUser, assignedParticipantId);
        }
        Debt debt = Debt.createManual(
                command.accountId(),
                assignedParticipantId,
                command.name(),
                command.description(),
                command.totalAmount(),
                command.installmentCount(),
                command.installmentAmount(),
                command.startDate(),
                command.dueDate(),
                command.notes(),
                command.initialRemainingBalance(),
                command.periodicInterestRate(),
                command.interestPeriod(),
                command.originatedOn(),
                command.includeInBudget()
        );
        if (command.includeInBudget() && command.budgetCategoryId() == null) {
            throw new BusinessRuleViolationException("DEBT_CATEGORY_REQUIRED", "A budget category is required when debt planning is enabled.");
        }
        if (command.budgetCategoryId() != null) {
            catalogValidationPort.findCategoryForValidation(command.accountId(), command.budgetCategoryId())
                    .filter(v -> v.status() == com.easyfinance.catalogs.domain.model.CatalogStatus.ACTIVE)
                    .orElseThrow(() -> new BusinessRuleViolationException("DEBT_CATEGORY_INVALID", "The budget category must belong to the account and be active."));
            debt = debt.withBudgetPlan(command.includeInBudget(), command.budgetCategoryId());
        }
        Debt saved = debtRepository.save(debt);
        if (saved.includeInBudget()) {
            if (saved.isInterestOnly()) {
                budgetDebtImpactPort.createInterestOnlyBudgetPlan(new CreateInterestOnlyBudgetPlanCommand(
                        saved.accountId(), saved.id(), saved.participantId(), saved.name(), saved.budgetCategoryId(), Money.cop(saved.expectedInterest()),
                        LocalDate.now(BusinessClock.ZONE)));
            }
            budgetDebtImpactPort.createImpactsForManualDebt(new CreateManualDebtBudgetPlanCommand(
                    saved.accountId(), saved.id(), saved.participantId(), saved.name(), saved.budgetCategoryId(), saved.installmentCount(),
                    saved.installmentAmount(), saved.startDate(), null));
        }
        recordAudit("DEBT_CREATED", saved, null, saved, currentUser);
        return toResponse(saved);
    }

    /**
     * The total amount is the initial principal: the INITIAL_PRINCIPAL movement is created in the same transaction.
     * No expense, income or cash movement is created.
     */
    private DebtResponse createInterestOnlyDebt(CreateManualDebtCommand command, CurrentUser currentUser, Long assignedParticipantId) {
        Debt debt = Debt.createInterestOnly(
                command.accountId(), assignedParticipantId, command.name(), command.description(), command.totalAmount(),
                command.startDate(), command.dueDate(), command.notes(), command.periodicInterestRate(),
                command.interestPeriod(), command.originatedOn(), command.installmentCount(), command.installmentAmount(), command.includeInBudget()
        );
        if (command.includeInBudget() && command.budgetCategoryId() == null) {
            throw new BusinessRuleViolationException("DEBT_CATEGORY_REQUIRED", "A budget category is required when debt planning is enabled.");
        }
        if (command.budgetCategoryId() != null) {
            catalogValidationPort.findCategoryForValidation(command.accountId(), command.budgetCategoryId())
                    .filter(v -> v.status() == com.easyfinance.catalogs.domain.model.CatalogStatus.ACTIVE)
                    .orElseThrow(() -> new BusinessRuleViolationException("DEBT_CATEGORY_INVALID", "The budget category must belong to the account and be active."));
            debt = debt.withBudgetPlan(command.includeInBudget(), command.budgetCategoryId());
        }
        Debt saved = debtRepository.save(debt);
        capitalMovementRecorder.register(
                currentUser,
                DebtCapitalMovement.initialPrincipal(saved.accountId(), saved.id(), saved.totalAmount(), command.initialPrincipalDate(), command.initialPrincipalDatePrecision(), null),
                BigDecimal.ZERO.setScale(2),
                saved.totalAmount().amount()
        );
        if (saved.includeInBudget()) {
            budgetDebtImpactPort.createInterestOnlyBudgetPlan(new CreateInterestOnlyBudgetPlanCommand(
                    saved.accountId(), saved.id(), saved.participantId(), saved.name(), saved.budgetCategoryId(),
                    Money.cop(saved.expectedInterest()), LocalDate.now(BusinessClock.ZONE)));
            budgetDebtImpactPort.materializeInterestOnlyForDebt(saved.accountId(), saved.id());
        }
        return toResponse(saved);
    }

    @Override
    @Transactional
    public DebtResponse createInstallmentExpenseDebt(CreateInstallmentExpenseDebtCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        expenseOriginValidationPort.validateInstallmentOrigin(command.accountId(), command.originExpenseId());
        Debt debt = Debt.createFromInstallmentExpense(
                command.accountId(),
                assignedParticipantId,
                command.originExpenseId(),
                command.name(),
                command.description(),
                command.totalAmount(),
                command.installmentCount(),
                command.installmentAmount(),
                command.firstInstallmentDate(),
                command.notes()
        );
        Debt savedDebt = debtRepository.save(debt);
        budgetDebtImpactPort.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(
                savedDebt.accountId(),
                savedDebt.id(),
                savedDebt.originExpenseId(),
                command.categoryId(),
                savedDebt.participantId(),
                savedDebt.name(),
                savedDebt.scheduledTotalAmount(),
                savedDebt.installmentCount(),
                savedDebt.installmentAmount(),
                savedDebt.startDate()
        ));
        return toResponse(savedDebt);
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DebtResponse> listDebts(ListDebtsQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        PageResponse<Debt> page = debtRepository.findAll(query);
        return new PageResponse<>(
                debtResponseAssembler.toResponses(page.content()),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DebtResponse getDebt(Long accountId, Long debtId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        return toResponse(findDebt(accountId, debtId));
    }

    @Override
    @Transactional
    public DebtResponse updateDebtBudgetPlan(UpdateDebtBudgetPlanCommand command) {
        CurrentUser currentUser = currentUser();
        accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        Debt debt = debtRepository.findByAccountIdAndIdForUpdate(command.accountId(), command.debtId())
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        if (command.includeInBudget() && command.budgetCategoryId() == null) {
            throw new BusinessRuleViolationException("DEBT_CATEGORY_REQUIRED", "A budget category is required when debt planning is enabled.");
        }
        if (command.budgetCategoryId() != null) {
            catalogValidationPort.findCategoryForValidation(command.accountId(), command.budgetCategoryId())
                    .filter(v -> v.status() == com.easyfinance.catalogs.domain.model.CatalogStatus.ACTIVE)
                    .orElseThrow(() -> new BusinessRuleViolationException("DEBT_CATEGORY_INVALID", "The budget category must belong to the account and be active."));
        }
        LocalDate effectiveDate = periodResolutionService == null
                ? LocalDate.now(BusinessClock.ZONE)
                : periodResolutionService.operative(command.accountId()).resolveDate(LocalDate.now(BusinessClock.ZONE)).start();
        Debt updated = debt.withBudgetPlan(command.includeInBudget(), command.budgetCategoryId());
        Debt saved = debtRepository.save(updated);
        if (command.includeInBudget()) {
            if (saved.isInterestOnly()) {
                budgetDebtImpactPort.createInterestOnlyBudgetPlan(new CreateInterestOnlyBudgetPlanCommand(
                        saved.accountId(), saved.id(), saved.participantId(), saved.name(), saved.budgetCategoryId(),
                        Money.cop(saved.expectedInterest()), effectiveDate));
                budgetDebtImpactPort.materializeInterestOnlyForDebt(saved.accountId(), saved.id());
            } else {
                budgetDebtImpactPort.createImpactsForManualDebt(new CreateManualDebtBudgetPlanCommand(
                        saved.accountId(), saved.id(), saved.participantId(), saved.name(), saved.budgetCategoryId(),
                        saved.installmentCount(), saved.installmentAmount(), saved.startDate(), effectiveDate));
            }
        } else {
            budgetDebtImpactPort.cancelFutureImpactsForDebt(saved.accountId(), saved.id(), effectiveDate);
        }
        return toResponse(saved);
    }

    @Override
    @Transactional
    public void cancelDebt(Long accountId, Long debtId) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, currentUser.participantId());
        // Debt row lock first (same order as every reconciliation operation), then check the reconciliations.
        Debt debt = debtRepository.findByAccountIdAndIdForUpdate(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        debt.ensureActive();
        ensureCanCancel(debt, access, currentUser.participantId());
        if (debt.isInterestOnly()) {
            consistencyGuard.requireConsistent(debt);
            // Reason: an open loan with registered payments (interest/capital history, possibly reconciled with expenses) must not be
            // cancelled silently: cancelling would hide the paid interest and break rollback/old-version compatibility and traceability.
            if (debtPaymentRepository.existsActiveByAccountIdAndDebtId(accountId, debtId)) {
                throw new BusinessRuleViolationException("DEBT_INTEREST_ONLY_CANCEL_WITH_ACTIVE_PAYMENTS",
                        "An interest-only debt with active payments cannot be cancelled. Cancel its payments first.");
            }
        }
        if (expenseReconciliationPort.existsForDebt(accountId, debtId)) {
            throw new BusinessRuleViolationException(
                    "DEBT_RECONCILED_CANCEL_NOT_ALLOWED",
                    "The debt has payments reconciled with expenses. Unlink the reconciliations before cancelling the debt."
            );
        }
        if (debt.sourceType() == DebtSourceType.INSTALLMENT_EXPENSE) {
            cancelDerivedDebt(accountId, debt);
            return;
        }
        Debt cancelled = debt.cancel();
        debtRepository.save(cancelled);
        recordAudit("DEBT_CANCELLED", debt, debt, cancelled, currentUser);
    }

    private void cancelDerivedDebt(Long accountId, Debt debt) {
        if (debt.originExpenseId() == null) {
            throw new BusinessRuleViolationException("DEBT_CANCEL_NOT_ALLOWED", "Installment expense debt requires origin expense.");
        }
        if (debtPaymentRepository.existsActiveByAccountIdAndDebtId(accountId, debt.id())) {
            throw new BusinessRuleViolationException("DERIVED_DEBT_HAS_PAYMENTS", "Derived debt with active payments cannot be cancelled.");
        }
        expenseOriginValidationPort.cancelInstallmentOrigin(accountId, debt.originExpenseId());
        budgetDebtImpactPort.cancelActiveImpactsForDebt(accountId, debt.id());
        debtRepository.save(debt.cancel());
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private void recordAudit(String type, Debt debt, Debt before, Debt after, CurrentUser actor) {
        if (audit == null) return;
        audit.record(new AuditEvent(type, "DEBT", debt.id(), debt.accountId(), actor.userId(), actor.participantId(), Map.of(),
                before == null ? null : debtSnapshot(before), debtSnapshot(after)));
    }

    private static Map<String, Object> debtSnapshot(Debt debt) {
        return Map.of("id", debt.id(), "name", debt.name(), "totalAmount", debt.totalAmount().amount(),
                "remainingBalance", debt.remainingBalance().amount(), "state", debt.state().name(), "sourceType", debt.sourceType().name());
    }

    private Long currentParticipantId() {
        return currentUser().participantId();
    }

    private Debt findDebt(Long accountId, Long debtId) {
        return debtRepository.findByAccountIdAndId(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
    }

    private void ensureCanCancel(Debt debt, AccountAccess access, Long participantId) {
        if (debt.participantId().equals(participantId) || access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        throw new ForbiddenOperationException("DEBT_CANCEL_NOT_ALLOWED", "Debt cancellation is not allowed.");
    }

    private DebtResponse toResponse(Debt debt) {
        return debtResponseAssembler.toResponse(debt);
    }
}
