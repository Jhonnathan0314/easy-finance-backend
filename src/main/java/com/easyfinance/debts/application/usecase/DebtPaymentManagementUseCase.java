package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.debts.application.command.RegisterDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.GetDebtPaymentPort;
import com.easyfinance.debts.application.port.in.ListDebtPaymentsPort;
import com.easyfinance.debts.application.port.in.ReconcileNewDebtPaymentPort;
import com.easyfinance.debts.application.port.in.RegisterDebtPaymentPort;
import com.easyfinance.debts.application.port.out.DebtCashSupportPort;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.query.ListDebtPaymentsQuery;
import com.easyfinance.debts.application.response.DebtPaymentResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.PageResponse;
import com.easyfinance.debts.application.response.RegisterDebtPaymentResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPayment;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.expenses.application.command.CreateDebtPaymentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateDebtPaymentExpensePort;
import com.easyfinance.expenses.application.port.in.DebtPaymentExpenseQueryPort;
import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.debts.application.service.DebtResponseAssembler;
import com.easyfinance.debts.application.service.InterestOnlyConsistencyGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import java.util.Map;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;

@Service
public class DebtPaymentManagementUseCase implements
        RegisterDebtPaymentPort,
        ListDebtPaymentsPort,
        GetDebtPaymentPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final DebtRepositoryPort debtRepository;
    private final DebtPaymentRepositoryPort paymentRepository;
    private final BudgetDebtImpactPort budgetDebtImpactPort;
    private final CreateDebtPaymentExpensePort createDebtPaymentExpensePort;
    @Autowired(required = false)
    private com.easyfinance.shared.infrastructure.lock.AccountWriteLock accountWriteLock;
    private final DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort;
    private final ReconcileNewDebtPaymentPort reconcileNewDebtPaymentPort;
    private final ExpenseReconciliationPort expenseReconciliationPort;
    private final DebtResponseAssembler debtResponseAssembler;
    private final InterestOnlyConsistencyGuard consistencyGuard;
    @Autowired(required = false)
    private AuditEventPort audit;
    @Autowired(required = false)
    private IdempotencyService idempotency;
    /** EF-09 (explicit payment method). Field-injected so the plain-constructor unit tests keep working; always present in the application. */
    @Autowired(required = false)
    private DebtCashSupportPort cashSupport;
    /** EF-09: MEMBERs cannot pay from a financial account they do not own (same rule as EF-08 incomes). */
    @Autowired(required = false)
    private com.easyfinance.shared.application.FinancialAccountOwnershipPort ownership;

    public DebtPaymentManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            BudgetDebtImpactPort budgetDebtImpactPort,
            CreateDebtPaymentExpensePort createDebtPaymentExpensePort,
            DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort,
            ReconcileNewDebtPaymentPort reconcileNewDebtPaymentPort,
            ExpenseReconciliationPort expenseReconciliationPort
    ) {
        this(currentUserProvider, accountAuthorizationService, assignedParticipantValidator, debtRepository, paymentRepository,
                budgetDebtImpactPort, createDebtPaymentExpensePort, debtPaymentExpenseQueryPort, reconcileNewDebtPaymentPort,
                expenseReconciliationPort, new DebtResponseAssembler(null), new InterestOnlyConsistencyGuard(null));
    }

    @Autowired
    public DebtPaymentManagementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            BudgetDebtImpactPort budgetDebtImpactPort,
            CreateDebtPaymentExpensePort createDebtPaymentExpensePort,
            DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort,
            ReconcileNewDebtPaymentPort reconcileNewDebtPaymentPort,
            ExpenseReconciliationPort expenseReconciliationPort,
            DebtResponseAssembler debtResponseAssembler,
            InterestOnlyConsistencyGuard consistencyGuard
    ) {
        this.consistencyGuard = consistencyGuard;
        this.debtResponseAssembler = debtResponseAssembler;
        this.reconcileNewDebtPaymentPort = reconcileNewDebtPaymentPort;
        this.expenseReconciliationPort = expenseReconciliationPort;
        this.debtPaymentExpenseQueryPort = debtPaymentExpenseQueryPort;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.debtRepository = debtRepository;
        this.paymentRepository = paymentRepository;
        this.budgetDebtImpactPort = budgetDebtImpactPort;
        this.createDebtPaymentExpensePort = createDebtPaymentExpensePort;
    }

    @Override
    @Transactional
    public RegisterDebtPaymentResponse registerDebtPayment(RegisterDebtPaymentCommand command) {
        CurrentUser currentUser = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        lockAccountWrite(command.accountId());
        var claim = claim(command, currentUser);
        if (claim != null && claim.replay()) {
            DebtPayment replayed = paymentRepository.findByAccountIdAndDebtIdAndId(command.accountId(), command.debtId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent debt payment resource is missing."));
            requireOwnFinancialAccount(access, replayed, replayed.paymentDate());
            Debt replayedDebt = debtRepository.findByAccountIdAndId(command.accountId(), command.debtId())
                    .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
            return new RegisterDebtPaymentResponse(toPaymentResponse(replayed), toDebtResponse(replayedDebt));
        }
        validateCashflowTreatmentCompatibility(command);
        Long assignedParticipantId = assignedParticipantValidator.resolveAssignedParticipantId(access, command.participantId());
        Debt debt = debtRepository.findByAccountIdAndIdForUpdate(command.accountId(), command.debtId())
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        consistencyGuard.requireConsistent(debt);
        if (command.shouldReconcileExpense()) {
            reconcileNewDebtPaymentPort.validateBeforeRegistration(debt, command.reconcileExpense());
        }
        Long explicitPaymentMethodId = resolveExplicitPaymentMethod(command);
        requireOwnFinancialAccount(access, command);
        DebtPayment payment = DebtPayment.create(
                command.accountId(),
                command.debtId(),
                assignedParticipantId,
                command.paymentType(),
                command.capitalAmount(),
                command.interestAmount(),
                command.paymentDate(),
                command.notes(),
                command.resolvedCashflowTreatment(),
                explicitPaymentMethodId
        );
        Debt updatedDebt = debt.applyPayment(payment.capitalAmount());
        DebtPayment savedPayment = paymentRepository.save(payment);
        Debt savedDebt = debtRepository.save(updatedDebt);
        if (savedDebt.originExpenseId() != null || savedDebt.includeInBudget()) {
            budgetDebtImpactPort.applyDebtPaymentToImpacts(new ApplyDebtPaymentImpactCommand(
                    savedDebt.accountId(),
                    savedDebt.id(),
                    savedDebt.isInterestOnly() ? savedPayment.interestAmount() : savedPayment.amount(),
                    savedDebt.state() == DebtState.PAID,
                    savedPayment.paymentDate(),
                    savedDebt.isInterestOnly()
            ));
        }
        if (savedDebt.isInterestOnly() && savedDebt.includeInBudget()) {
            budgetDebtImpactPort.refreshInterestOnlyBudgetPlan(savedDebt.accountId(), savedDebt.id(),
                    com.easyfinance.shared.domain.Money.cop(savedDebt.expectedInterest()));
        }
        Long createdExpenseId = null;
        if (command.shouldCreateExpense()) {
            validateAssociatedExpenseRequest(command);
            ExpenseResponse expense = createDebtPaymentExpensePort.createDebtPaymentExpense(new CreateDebtPaymentExpenseCommand(
                    command.accountId(),
                    command.categoryId(),
                    command.paymentMethodId(),
                    assignedParticipantId,
                    command.debtId(),
                    savedPayment.id(),
                    command.expenseDescription(),
                    command.totalAmount(),
                    command.paymentDate()
            ));
            createdExpenseId = expense.id();
        }
        if (command.shouldReconcileExpense()) {
            // Same transaction and same debt lock: if linking or auditing fails, the payment and its effects roll back.
            // The debt state before applying the payment is used so the preview fingerprint stays comparable.
            reconcileNewDebtPaymentPort.reconcileRegisteredPayment(currentUser, access, debt, savedPayment, command.reconcileExpense());
        }
        if (audit != null) audit.record(new AuditEvent("DEBT_PAYMENT_REGISTERED", "DEBT_PAYMENT", savedPayment.id(), savedPayment.accountId(),
                currentUser.userId(), currentUser.participantId(), Map.of("debtId", savedPayment.debtId(), "paymentType", savedPayment.paymentType().name()),
                null, paymentSnapshot(savedPayment)));
        if (claim != null) idempotency.complete(claim, ResourceType.DEBT_PAYMENT, savedPayment.id());
        return new RegisterDebtPaymentResponse(toPaymentResponse(savedPayment), toDebtResponse(savedDebt), createdExpenseId);
    }

    private void lockAccountWrite(Long accountId) {
        if (accountWriteLock != null) accountWriteLock.lockWrite(accountId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DebtPaymentResponse> listDebtPayments(ListDebtPaymentsQuery query) {
        accountAuthorizationService.requireActiveMember(query.accountId(), currentParticipantId());
        debtRepository.findByAccountIdAndId(query.accountId(), query.debtId())
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        PageResponse<DebtPayment> page = paymentRepository.findAll(query);
        return new PageResponse<>(
                page.content().stream().map(this::toPaymentResponse).toList(),
                page.page(),
                page.size(),
                page.totalElements(),
                page.totalPages()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DebtPaymentResponse getDebtPayment(Long accountId, Long debtId, Long paymentId) {
        accountAuthorizationService.requireActiveMember(accountId, currentParticipantId());
        debtRepository.findByAccountIdAndId(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        return paymentRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, paymentId)
                .map(this::toPaymentResponse)
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_NOT_FOUND", "Debt payment was not found."));
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private static Map<String, Object> paymentSnapshot(DebtPayment payment) {
        return Map.of("id", payment.id(), "debtId", payment.debtId(), "capitalAmount", payment.capitalAmount().amount(),
                "interestAmount", payment.interestAmount().amount(), "paymentDate", payment.paymentDate(), "status", payment.status().name());
    }

    private IdempotencyService.Claim claim(RegisterDebtPaymentCommand command, CurrentUser user) {
        if (idempotency == null || RequestIdempotencyContext.key() == null) return null;
        return idempotency.claim(command.accountId(), IdempotentOperation.REGISTER_DEBT_PAYMENT,
                RequestIdempotencyContext.key(), RequestHash.of(command), user.userId());
    }

    private Long currentParticipantId() {
        return currentUser().participantId();
    }

    /**
     * A payment already withheld from the registered income has no cash movement of its own, so an associated
     * expense (which represents a cash outflow) is contradictory. Validated before anything is persisted.
     */
    private static void validateCashflowTreatmentCompatibility(RegisterDebtPaymentCommand command) {
        if (command.shouldReconcileExpense()) {
            if (command.shouldCreateExpense()) {
                throw new BusinessRuleViolationException(
                        "DEBT_PAYMENT_RECONCILIATION_CREATE_EXPENSE_NOT_ALLOWED",
                        "An associated expense cannot be created when reconciling the payment with an existing expense."
                );
            }
            if (command.resolvedCashflowTreatment() == DebtPaymentCashflowTreatment.ALREADY_WITHHELD) {
                throw new BusinessRuleViolationException(
                        "DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_CASH_OUTFLOW",
                        "A payment already withheld from the registered income cannot be reconciled with an expense."
                );
            }
        }
        if (command.resolvedCashflowTreatment() == DebtPaymentCashflowTreatment.ALREADY_WITHHELD && command.shouldCreateExpense()) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED",
                    "An associated expense cannot be created for a debt payment that was already withheld from the registered income."
            );
        }
    }

    /**
     * EF-09: the payment method of a payment WITHOUT an associated or reconciled expense is the payment's own (its cash movement then lands in the financial
     * account of that method). With an expense the method is the expense's (unchanged behavior). A payment already withheld has no cash movement: 422.
     */
    private Long resolveExplicitPaymentMethod(RegisterDebtPaymentCommand command) {
        if (command.paymentMethodId() == null) {
            return null;
        }
        if (command.resolvedCashflowTreatment() == DebtPaymentCashflowTreatment.ALREADY_WITHHELD) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_METHOD_NOT_ALLOWED", "A payment already withheld from the income has no cash movement, so it cannot carry a payment method.");
        }
        if (command.shouldCreateExpense() || command.shouldReconcileExpense() || cashSupport == null) {
            return null;
        }
        var method = cashSupport.lockPaymentMethod(command.accountId(), command.paymentMethodId()).orElse(null);
        if (method == null || !"ACTIVE".equals(method.status())) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_METHOD_INVALID", "The payment method must be an active payment method of the account.");
        }
        return command.paymentMethodId();
    }

    /** The method that moves the money (explicit, or the one of the associated expense) must not resolve to a financial account of another participant for a MEMBER. */
    private void requireOwnFinancialAccount(AccountAccess access, RegisterDebtPaymentCommand command) {
        if (ownership == null || command.paymentMethodId() == null || command.resolvedCashflowTreatment() == DebtPaymentCashflowTreatment.ALREADY_WITHHELD
                || command.shouldReconcileExpense() || access.membership().role() == com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        ownership.requireOwnedByMember(command.accountId(), command.paymentMethodId(), command.paymentDate(), access.membership().participantId(), DebtCapitalMovementUseCase.FORBIDDEN_CODE);
    }

    private void requireOwnFinancialAccount(AccountAccess access, DebtPayment payment, java.time.LocalDate date) {
        if (ownership == null || payment.paymentMethodId() == null
                || access.membership().role() == com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        ownership.requireOwnedByMember(payment.accountId(), payment.paymentMethodId(), date,
                access.membership().participantId(), DebtCapitalMovementUseCase.FORBIDDEN_CODE);
    }

    private static void validateAssociatedExpenseRequest(RegisterDebtPaymentCommand command) {
        if (command.categoryId() == null) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_EXPENSE_CATEGORY_REQUIRED", "Category is required when creating an associated expense.");
        }
        if (command.paymentMethodId() == null) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_EXPENSE_PAYMENT_METHOD_REQUIRED", "Payment method is required when creating an associated expense.");
        }
        if (command.expenseDescription() == null || command.expenseDescription().isBlank()) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_EXPENSE_DESCRIPTION_REQUIRED", "Expense description is required when creating an associated expense.");
        }
    }

    private DebtPaymentResponse toPaymentResponse(DebtPayment payment) {
        Long effectivePaymentMethodId = payment.paymentMethodId();
        ExpenseResponse associatedExpense = null;
        if (effectivePaymentMethodId == null && payment.id() != null) {
            associatedExpense = expenseReconciliationPort.findByPayment(payment.accountId(), payment.id())
                    .or(() -> debtPaymentExpenseQueryPort.findActiveExpenseForDebtPayment(payment.accountId(), payment.id()))
                    .orElse(null);
            if (associatedExpense != null) effectivePaymentMethodId = associatedExpense.paymentMethodId();
        } else if (payment.id() != null) {
            associatedExpense = expenseReconciliationPort.findByPayment(payment.accountId(), payment.id())
                    .or(() -> debtPaymentExpenseQueryPort.findActiveExpenseForDebtPayment(payment.accountId(), payment.id()))
                    .orElse(null);
        }
        return new DebtPaymentResponse(
                payment.id(),
                payment.accountId(),
                payment.debtId(),
                payment.participantId(),
                payment.paymentType().name(),
                payment.amount().amount(),
                payment.capitalAmount().amount(),
                payment.interestAmount().amount(),
                payment.amount().currency().name(),
                payment.paymentDate(),
                payment.notes(),
                payment.status().name(),
                payment.createdAt(),
                payment.updatedAt(),
                payment.id() != null && debtPaymentExpenseQueryPort.hasActiveExpenseForDebtPayment(payment.accountId(), payment.id()),
                payment.cashflowTreatment().name(),
                payment.id() == null ? null : expenseReconciliationPort.findByPayment(payment.accountId(), payment.id()).map(ExpenseResponse::id).orElse(null),
                null,
                effectivePaymentMethodId,
                associatedExpense == null ? null : associatedExpense.description()
        );
    }

    private DebtResponse toDebtResponse(Debt debt) {
        return debtResponseAssembler.toResponse(debt);
    }
}
