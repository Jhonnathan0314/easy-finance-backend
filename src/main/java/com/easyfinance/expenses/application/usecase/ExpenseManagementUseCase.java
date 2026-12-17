package com.easyfinance.expenses.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.catalogs.application.port.in.CatalogValidationPort;
import com.easyfinance.catalogs.application.validation.CategoryValidationView;
import com.easyfinance.catalogs.application.validation.PaymentMethodValidationView;
import com.easyfinance.catalogs.domain.model.CatalogStatus;
import com.easyfinance.catalogs.domain.model.CategoryType;
import com.easyfinance.debts.application.command.CreateInstallmentExpenseDebtCommand;
import com.easyfinance.debts.application.port.in.CreateInstallmentExpenseDebtPort;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.expenses.application.command.CreateDebtPaymentExpenseCommand;
import com.easyfinance.expenses.application.command.CreateExpenseCommand;
import com.easyfinance.expenses.application.command.CreateImportedExpenseCommand;
import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.command.DuplicateExpenseCommand;
import com.easyfinance.expenses.application.command.UpdateExpenseCommand;
import com.easyfinance.expenses.application.service.InstallmentFinancialStateService;
import com.easyfinance.expenses.domain.model.InstallmentFinancialAssessment;
import com.easyfinance.expenses.application.port.in.CancelExpensePort;
import com.easyfinance.expenses.application.port.in.CreateDebtPaymentExpensePort;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.expenses.application.port.in.CreateImportedExpensePort;
import com.easyfinance.expenses.application.port.in.CreateExpensePort;
import com.easyfinance.expenses.application.port.in.DuplicateExpensePort;
import com.easyfinance.expenses.application.port.in.GetExpensePort;
import com.easyfinance.expenses.application.port.in.ListExpensesPort;
import com.easyfinance.expenses.application.port.in.UpdateExpensePort;
import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.application.response.PageResponse;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpenseSourceType;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.application.CashReferenceGuardPort;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;

@Service
public class ExpenseManagementUseCase implements
        CreateExpensePort,
        CreateDebtPaymentExpensePort,
        CreateImportedExpensePort,
        CreateInstallmentExpensePort,
        ListExpensesPort,
        GetExpensePort,
        UpdateExpensePort,
        CancelExpensePort,
        DuplicateExpensePort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final CatalogValidationPort catalogValidationPort;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final CreateInstallmentExpenseDebtPort createInstallmentExpenseDebtPort;
    private final ExpenseRepositoryPort expenseRepository;
    private final InstallmentFinancialStateService installmentFinancialStateService;
    private CashReferenceGuardPort referenceGuard;
    private com.easyfinance.shared.application.FundReferenceGuardPort fundGuard;
    private com.easyfinance.shared.application.CardReferenceGuardPort cardGuard;
    private com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard;
    private com.easyfinance.shared.application.ProjectReferenceGuardPort projectGuard;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditEventPort audit;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IdempotencyService idempotency;
    private DebtPaymentRepositoryPort debtPaymentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDebtPaymentRepository(DebtPaymentRepositoryPort debtPaymentRepository) {
        this.debtPaymentRepository = debtPaymentRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProjectGuard(com.easyfinance.shared.application.ProjectReferenceGuardPort projectGuard) {
        this.projectGuard = projectGuard;
    }

    /** EF-12: an expense that an active asset capitalization references cannot be cancelled or edited in amount, date or payment method. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAssetGuard(com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard) {
        this.assetGuard = assetGuard;
    }

    /** EF-11: an expense that card refunds / classified card charges reference cannot be cancelled, reduced or moved. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardGuard(com.easyfinance.shared.application.CardReferenceGuardPort cardGuard) {
        this.cardGuard = cardGuard;
    }

    /** EF-10: an expense that fund utilizations reference cannot be cancelled or reduced below what is covered. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFundGuard(com.easyfinance.shared.application.FundReferenceGuardPort fundGuard) {
        this.fundGuard = fundGuard;
    }

    /** EF-09: an expense that money-lent movements reference cannot be cancelled or reduced below what is referenced. Absent in plain unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReferenceGuard(CashReferenceGuardPort referenceGuard) {
        this.referenceGuard = referenceGuard;
    }

    public ExpenseManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            CatalogValidationPort catalogValidationPort,
            AssignedParticipantValidator assignedParticipantValidator,
            CreateInstallmentExpenseDebtPort createInstallmentExpenseDebtPort,
            ExpenseRepositoryPort expenseRepository,
            InstallmentFinancialStateService installmentFinancialStateService
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.catalogValidationPort = catalogValidationPort;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.createInstallmentExpenseDebtPort = createInstallmentExpenseDebtPort;
        this.expenseRepository = expenseRepository;
        this.installmentFinancialStateService = installmentFinancialStateService;
    }

    @Override
    @Transactional
    public ExpenseResponse createExpense(CreateExpenseCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        validateCategory(command.accountId(), command.categoryId());
        validatePaymentMethod(command.accountId(), command.paymentMethodId());
        var claim = claim(IdempotentOperation.CREATE_EXPENSE, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) {
            return toResponse(expenseRepository.findByAccountIdAndId(command.accountId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent expense resource is missing.")));
        }
        Expense expense = Expense.createSimple(
                command.accountId(),
                command.categoryId(),
                command.paymentMethodId(),
                assignedParticipantId,
                command.description(),
                command.amount(),
                command.expenseDate(),
                command.paymentState()
        );
        Expense saved = expenseRepository.save(expense);
        recordAudit("EXPENSE_CREATED", saved, null, saved, currentUser);
        complete(claim, ResourceType.EXPENSE, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public ExpenseResponse createImportedExpense(CreateImportedExpenseCommand command) {
        lockAccountWrite(command.accountId());
        validateCategory(command.accountId(), command.categoryId());
        validatePaymentMethod(command.accountId(), command.paymentMethodId());
        Expense expense = Expense.createImported(
                command.accountId(),
                command.categoryId(),
                command.paymentMethodId(),
                command.participantId(),
                command.description(),
                command.amount(),
                command.expenseDate(),
                command.paymentState()
        );
        return toResponse(expenseRepository.save(expense));
    }

    @Override
    @Transactional
    public ExpenseResponse createDebtPaymentExpense(CreateDebtPaymentExpenseCommand command) {
        lockAccountWrite(command.accountId());
        validateCategory(command.accountId(), command.categoryId());
        validatePaymentMethod(command.accountId(), command.paymentMethodId());
        Expense expense = Expense.createDebtPayment(
                command.accountId(),
                command.categoryId(),
                command.paymentMethodId(),
                command.participantId(),
                command.debtId(),
                command.debtPaymentId(),
                command.description(),
                command.amount(),
                command.expenseDate()
        );
        return toResponse(expenseRepository.save(expense));
    }

    @Override
    @Transactional
    public ExpenseResponse createInstallmentExpense(CreateInstallmentExpenseCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        validateCategory(command.accountId(), command.categoryId());
        validatePaymentMethod(command.accountId(), command.paymentMethodId());
        validateInstallmentData(command.installmentCount(), command.installmentAmount(), command.firstInstallmentDate());
        financedTotal(command.installmentAmount(), command.installmentCount(), command.totalAmount());
        var claim = claim(IdempotentOperation.CREATE_INSTALLMENT_EXPENSE, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) {
            return toResponseWithFinancialState(expenseRepository.findByAccountIdAndId(command.accountId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent installment expense resource is missing.")));
        }
        Expense expense = Expense.createInstallment(
                command.accountId(),
                command.categoryId(),
                command.paymentMethodId(),
                assignedParticipantId,
                command.description(),
                command.totalAmount(),
                command.expenseDate()
        );
        Expense savedExpense = expenseRepository.save(expense);
        try {
            createInstallmentExpenseDebtPort.createInstallmentExpenseDebt(new CreateInstallmentExpenseDebtCommand(
                    command.accountId(),
                    assignedParticipantId,
                    savedExpense.id(),
                    savedExpense.categoryId(),
                    command.debtName() == null || command.debtName().isBlank() ? command.description() : command.debtName(),
                    command.description(),
                    command.totalAmount(),
                    command.installmentCount(),
                    command.installmentAmount(),
                    command.firstInstallmentDate(),
                    command.notes()
            ));
        } catch (DomainException ex) {
            throw new BusinessRuleViolationException("INSTALLMENT_EXPENSE_DEBT_CREATION_FAILED", "Installment expense debt could not be created.", ex);
        }
        recordAudit("EXPENSE_CREATED", savedExpense, null, savedExpense, currentUser);
        complete(claim, ResourceType.EXPENSE, savedExpense.id());
        return toResponseWithFinancialState(savedExpense);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ExpenseResponse> listExpenses(ListExpensesQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        PageResponse<Expense> page = expenseRepository.findAll(query);
        return new PageResponse<>(
                toResponses(query.accountId(), page.content()),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public ExpenseResponse getExpense(Long accountId, Long expenseId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        return toResponseWithFinancialState(findExpense(accountId, expenseId));
    }

    @Override
    @Transactional
    public ExpenseResponse updateExpense(UpdateExpenseCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Expense expense = findExpenseForUpdate(command.accountId(), command.expenseId());
        ensureCanMutate(expense, access, currentUser.participantId(), "EXPENSE_UPDATE_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.UPDATE_EXPENSE, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) return toResponse(findExpense(command.accountId(), claim.resourceId()));
        expense.ensureActive();
        ensureSimpleExpenseLifecycleOperation(expense, "INSTALLMENT_EXPENSE_UPDATE_NOT_ALLOWED", "Installment expense update is not available in this phase.");
        ensureNotDebtPaymentOrigin(expense, "EXPENSE_DEBT_PAYMENT_UPDATE_NOT_ALLOWED", "Expense originated from a debt payment and must be managed from the associated debt.");
        if (referenceGuard != null && command.amount() != null && command.amount().amount().compareTo(expense.amount().amount()) < 0) {
            referenceGuard.requireRecordCanChange(command.accountId(), CashReferenceGuardPort.RecordKind.EXPENSE, expense.id(), command.amount().amount());
        }
        if (fundGuard != null && command.amount() != null && command.amount().amount().compareTo(expense.amount().amount()) < 0) {
            fundGuard.requireExpenseAmountChange(command.accountId(), expense.id(), command.amount().amount());
        }
        if (assetGuard != null) {
            assetGuard.requireExpenseUnchanged(command.accountId(), expense.id(), command.amount() == null ? null : command.amount().amount(), command.expenseDate(), command.paymentMethodId());
        }
        if (projectGuard != null) {
            projectGuard.requireExpenseUnchanged(command.accountId(), expense.id(), command.amount() == null ? null : command.amount().amount(), command.expenseDate(), command.paymentMethodId());
        }
        if (cardGuard != null) {
            if (command.amount() != null && command.amount().amount().compareTo(expense.amount().amount()) < 0) {
                cardGuard.requireExpenseAmountChange(command.accountId(), expense.id(), command.amount().amount());
            }
            cardGuard.requireExpensePlacementUnchanged(command.accountId(), expense.id(), command.paymentMethodId(), command.expenseDate());
        }
        validateCategory(command.accountId(), command.categoryId());
        validatePaymentMethod(command.accountId(), command.paymentMethodId());
        Long assignedParticipantId = command.participantId() == null
                ? expense.participantId()
                : assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        Expense updated = expense.update(
                command.categoryId(),
                command.paymentMethodId(),
                assignedParticipantId,
                command.description(),
                command.amount(),
                command.expenseDate(),
                command.paymentState()
        );
        Expense saved = expenseRepository.save(updated);
        recordAudit("EXPENSE_UPDATED", saved, expense, saved, currentUser);
        complete(claim, ResourceType.EXPENSE, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public ExpenseResponse duplicateExpense(DuplicateExpenseCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        Expense source = findExpenseForUpdate(command.accountId(), command.expenseId());
        ensureCanMutate(source, access, currentUser.participantId(), "EXPENSE_DUPLICATE_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.DUPLICATE_EXPENSE, command, command.accountId(), currentUser);
        if (claim != null && claim.replay()) {
            return toResponse(expenseRepository.findByAccountIdAndId(command.accountId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent duplicated expense resource is missing.")));
        }
        source.ensureNotReconciled("EXPENSE_RECONCILED_DUPLICATE_NOT_ALLOWED", "A reconciled expense cannot be duplicated. Unlink the reconciliation first.");
        if (source.status() != ExpenseStatus.ACTIVE) {
            throw new BusinessRuleViolationException("EXPENSE_DUPLICATE_NOT_ALLOWED", "Only active expenses can be duplicated.");
        }
        if (source.expenseType() != ExpenseType.SIMPLE) {
            throw new BusinessRuleViolationException("EXPENSE_DUPLICATE_NOT_ALLOWED", "Only simple expenses can be duplicated.");
        }
        validateCategory(command.accountId(), source.categoryId());
        validatePaymentMethod(command.accountId(), source.paymentMethodId());
        Expense duplicate = Expense.createSimple(
                source.accountId(),
                source.categoryId(),
                source.paymentMethodId(),
                source.participantId(),
                command.description() == null || command.description().isBlank() ? source.description() : command.description(),
                command.amount() == null ? source.amount() : command.amount(),
                command.expenseDate(),
                command.paymentState() == null ? source.paymentState() : command.paymentState()
        );
        Expense saved = expenseRepository.save(duplicate);
        recordAudit("EXPENSE_CREATED", saved, null, saved, currentUser);
        complete(claim, ResourceType.EXPENSE, saved.id());
        return toResponse(saved);
    }

    @Override
    @Transactional
    public void cancelExpense(Long accountId, Long expenseId) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, currentUser.participantId());
        Expense expense = findExpenseForUpdate(accountId, expenseId);
        ensureCanMutate(expense, access, currentUser.participantId(), "EXPENSE_CANCEL_NOT_ALLOWED");
        var claim = claim(IdempotentOperation.CANCEL_EXPENSE, Map.of("accountId", accountId, "expenseId", expenseId), accountId, currentUser);
        if (claim != null && claim.replay()) return;
        expense.ensureActive();
        ensureSimpleExpenseLifecycleOperation(expense, "INSTALLMENT_EXPENSE_CANCEL_NOT_ALLOWED", "Installment expense cancellation is not available in this phase.");
        ensureNotDebtPaymentOrigin(expense, "EXPENSE_DEBT_PAYMENT_CANCEL_NOT_ALLOWED", "Expense originated from a debt payment and must be managed from the associated debt.");
        if (referenceGuard != null) {
            referenceGuard.requireRecordCanChange(accountId, CashReferenceGuardPort.RecordKind.EXPENSE, expense.id(), BigDecimal.ZERO);
        }
        if (fundGuard != null) {
            fundGuard.requireExpenseCanChange(accountId, expense.id(), BigDecimal.ZERO);
        }
        if (assetGuard != null) {
            assetGuard.requireExpenseNotReferenced(accountId, expense.id());
        }
        if (projectGuard != null) {
            projectGuard.requireExpenseCanChange(accountId, expense.id(), BigDecimal.ZERO);
        }
        if (cardGuard != null) {
            cardGuard.requireExpenseCanChange(accountId, expense.id(), BigDecimal.ZERO);
        }
        Expense cancelled = expense.cancel();
        expenseRepository.save(cancelled);
        recordAudit("EXPENSE_CANCELLED", expense, expense, cancelled, currentUser);
        complete(claim, ResourceType.EXPENSE, expenseId);
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    private void recordAudit(String type, Expense aggregate, Expense before, Expense after, CurrentUser user) {
        if (audit == null) return;
        audit.record(new AuditEvent(type, "EXPENSE", aggregate.id(), aggregate.accountId(), user.userId(), user.participantId(), Map.of(),
                before == null ? null : expenseSnapshot(before), expenseSnapshot(after)));
    }

    private IdempotencyService.Claim claim(IdempotentOperation operation, Object request, Long accountId, CurrentUser user) {
        if (idempotency == null || RequestIdempotencyContext.key() == null) return null;
        return idempotency.claim(accountId, operation, RequestIdempotencyContext.key(), RequestHash.of(request), user.userId());
    }

    private void complete(IdempotencyService.Claim claim, ResourceType type, Long id) {
        if (claim != null) idempotency.complete(claim, type, id);
    }

    private static Map<String, Object> expenseSnapshot(Expense expense) {
        return Map.of("id", expense.id(), "categoryId", expense.categoryId(), "participantId", expense.participantId(),
                "amount", expense.amount().amount(), "expenseDate", expense.expenseDate(), "paymentState", expense.paymentState().name(),
                "status", expense.status().name(), "expenseType", expense.expenseType().name());
    }

    private Long currentParticipantId() {
        return currentUser().participantId();
    }

    private Expense findExpense(Long accountId, Long expenseId) {
        return expenseRepository.findByAccountIdAndId(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
    }

    /** Row lock first, reconciliation checked afterwards: a concurrent reconcile/unlink is serialized with this write. */
    private Expense findExpenseForUpdate(Long accountId, Long expenseId) {
        return expenseRepository.findByAccountIdAndIdForUpdate(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
    }

    private void ensureCanMutate(Expense expense, AccountAccess access, Long participantId, String errorCode) {
        if (expense.participantId().equals(participantId) || access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        throw new ForbiddenOperationException(errorCode, "Expense operation is not allowed.");
    }

    private void ensureSimpleExpenseLifecycleOperation(Expense expense, String code, String message) {
        if (expense.expenseType() == ExpenseType.INSTALLMENT) {
            throw new BusinessRuleViolationException(code, message);
        }
    }

    private void ensureNotDebtPaymentOrigin(Expense expense, String code, String message) {
        if (expense.sourceType() == ExpenseSourceType.DEBT_PAYMENT) {
            throw new BusinessRuleViolationException(code, message);
        }
    }

    private void validateCategory(Long accountId, Long categoryId) {
        if (categoryId == null) {
            throw new BusinessRuleViolationException("EXPENSE_CATEGORY_REQUIRED", "Expense category is required.");
        }
        CategoryValidationView category = catalogValidationPort.findCategoryForValidation(accountId, categoryId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_CATEGORY_NOT_FOUND", "Expense category was not found."));
        if (category.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("EXPENSE_CATEGORY_INACTIVE", "Expense category is inactive.");
        }
        if (category.type() != CategoryType.EXPENSE) {
            throw new BusinessRuleViolationException("EXPENSE_CATEGORY_INVALID_TYPE", "Expense category must be an EXPENSE category.");
        }
    }

    private void validatePaymentMethod(Long accountId, Long paymentMethodId) {
        if (paymentMethodId == null) {
            throw new BusinessRuleViolationException("EXPENSE_PAYMENT_METHOD_REQUIRED", "Expense payment method is required.");
        }
        PaymentMethodValidationView paymentMethod = catalogValidationPort.findPaymentMethodForValidation(accountId, paymentMethodId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_PAYMENT_METHOD_NOT_FOUND", "Expense payment method was not found."));
        if (paymentMethod.status() != CatalogStatus.ACTIVE) {
            throw new BusinessRuleViolationException("EXPENSE_PAYMENT_METHOD_INACTIVE", "Expense payment method is inactive.");
        }
    }

    private void validateInstallmentData(Integer installmentCount, Money installmentAmount, java.time.LocalDate firstInstallmentDate) {
        if (installmentCount == null || installmentCount <= 0) {
            throw new BusinessRuleViolationException("DEBT_INSTALLMENT_COUNT_INVALID", "Installment count must be greater than zero.");
        }
        if (installmentAmount == null || installmentAmount.amount().signum() <= 0) {
            throw new BusinessRuleViolationException("DEBT_INSTALLMENT_AMOUNT_INVALID", "Installment amount must be greater than zero.");
        }
        if (firstInstallmentDate == null) {
            throw new BusinessRuleViolationException("INSTALLMENT_EXPENSE_INVALID", "First installment date is required.");
        }
    }

    private Money financedTotal(Money installmentAmount, Integer installmentCount, Money originalTotalAmount) {
        BigDecimal financedAmount = installmentAmount.amount().multiply(BigDecimal.valueOf(installmentCount));
        if (financedAmount.compareTo(originalTotalAmount.amount()) < 0) {
            throw new BusinessRuleViolationException("INSTALLMENT_FINANCED_TOTAL_INVALID", "Installment total cannot be lower than original expense amount.");
        }
        return Money.cop(financedAmount);
    }

    /** One grouped debt read for the whole page (no N+1); SIMPLE expenses keep financialState/installmentDebt null. */
    private List<ExpenseResponse> toResponses(Long accountId, List<Expense> expenses) {
        Map<Long, InstallmentFinancialAssessment> assessments = installmentFinancialStateService.assess(accountId, expenses);
        return expenses.stream().map(expense -> withFinancialState(toResponse(expense), assessments.get(expense.id()))).toList();
    }

    private ExpenseResponse toResponseWithFinancialState(Expense expense) {
        return toResponses(expense.accountId(), List.of(expense)).get(0);
    }

    private static ExpenseResponse withFinancialState(ExpenseResponse response, InstallmentFinancialAssessment assessment) {
        return assessment == null
                ? response
                : response.withInstallmentFinancialState(assessment.state().name(), InstallmentFinancialStateService.toSummary(assessment));
    }

    private ExpenseResponse toResponse(Expense expense) {
        Long responseDebtId = expense.sourceDebtId();
        if (responseDebtId == null && expense.reconciliation() != null && debtPaymentRepository != null) {
            responseDebtId = debtPaymentRepository.findByAccountIdAndId(expense.accountId(), expense.reconciliation().debtPaymentId())
                    .map(payment -> payment.debtId())
                    .orElse(null);
        }
        return new ExpenseResponse(
                expense.id(),
                expense.accountId(),
                expense.categoryId(),
                expense.paymentMethodId(),
                expense.participantId(),
                expense.description(),
                expense.amount().amount(),
                expense.amount().currency().name(),
                expense.expenseDate(),
                expense.paymentState().name(),
                expense.status().name(),
                expense.expenseType().name(),
                expense.sourceType().name(),
                expense.sourceDebtPaymentId(),
                responseDebtId,
                expense.createdAt(),
                expense.updatedAt(),
                expense.reconciliation() == null ? null : expense.reconciliation().debtPaymentId(),
                expense.reconciliation() == null ? null : expense.reconciliation().differenceTreatment().name(),
                expense.reconciliation() == null ? null : expense.reconciliation().reconciledAt(),
                expense.reconciliation() == null ? null : expense.reconciliation().reconciledBy()
        );
    }
}
