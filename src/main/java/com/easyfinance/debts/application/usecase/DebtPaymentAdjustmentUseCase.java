package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.debts.application.command.UpdateDebtPaymentCommand;
import com.easyfinance.debts.application.port.in.CancelDebtPaymentPort;
import com.easyfinance.debts.application.port.in.UpdateDebtPaymentPort;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtCashSupportPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.response.DebtPaymentResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterDebtPaymentResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPayment;
import com.easyfinance.debts.domain.model.DebtPaymentStatus;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.expenses.application.port.in.DebtPaymentExpenseSyncPort;
import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.expenses.application.port.in.DebtPaymentExpenseQueryPort;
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

/**
 * Edits or cancels a debt payment, keeping its associated expense (if any) in sync. Both operations first revert the
 * original payment (debt balance and budget impacts) and, for edits, apply the new values.
 */
@Service
public class DebtPaymentAdjustmentUseCase implements UpdateDebtPaymentPort, CancelDebtPaymentPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final DebtRepositoryPort debtRepository;
    private final DebtPaymentRepositoryPort paymentRepository;
    private final BudgetDebtImpactPort budgetDebtImpactPort;
    private final DebtPaymentExpenseSyncPort debtPaymentExpenseSyncPort;
    private final ExpenseReconciliationPort expenseReconciliationPort;
    private final DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort;
    private final DebtResponseAssembler debtResponseAssembler;
    private final InterestOnlyConsistencyGuard consistencyGuard;
    @Autowired(required = false)
    private AuditEventPort audit;
    @Autowired(required = false)
    private IdempotencyService idempotency;
    /** EF-09: MEMBERs cannot modify or cancel payments that move a financial account they do not own (same rule as EF-08 incomes). */
    @Autowired(required = false)
    private com.easyfinance.shared.application.FinancialAccountOwnershipPort ownership;
    @Autowired(required = false)
    private DebtCashSupportPort cashSupport;

    public DebtPaymentAdjustmentUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            BudgetDebtImpactPort budgetDebtImpactPort,
            DebtPaymentExpenseSyncPort debtPaymentExpenseSyncPort,
            ExpenseReconciliationPort expenseReconciliationPort
    ) {
        this(currentUserProvider, accountAuthorizationService, debtRepository, paymentRepository, budgetDebtImpactPort,
                debtPaymentExpenseSyncPort, expenseReconciliationPort, new DebtResponseAssembler(null), new InterestOnlyConsistencyGuard(null), null);
    }

    @Autowired
    public DebtPaymentAdjustmentUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            BudgetDebtImpactPort budgetDebtImpactPort,
            DebtPaymentExpenseSyncPort debtPaymentExpenseSyncPort,
            ExpenseReconciliationPort expenseReconciliationPort,
            DebtResponseAssembler debtResponseAssembler,
            InterestOnlyConsistencyGuard consistencyGuard,
            DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort
    ) {
        this.consistencyGuard = consistencyGuard;
        this.debtResponseAssembler = debtResponseAssembler;
        this.expenseReconciliationPort = expenseReconciliationPort;
        this.debtPaymentExpenseQueryPort = debtPaymentExpenseQueryPort;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.debtRepository = debtRepository;
        this.paymentRepository = paymentRepository;
        this.budgetDebtImpactPort = budgetDebtImpactPort;
        this.debtPaymentExpenseSyncPort = debtPaymentExpenseSyncPort;
    }

    @Override
    @Transactional
    public RegisterDebtPaymentResponse updateDebtPayment(UpdateDebtPaymentCommand command) {
        com.easyfinance.accounts.application.service.AccountAccess access = authorize(command.accountId());
        var claim = claim(IdempotentOperation.UPDATE_DEBT_PAYMENT, command, command.accountId());
        if (claim != null && claim.replay()) {
            DebtPayment replayed = paymentRepository.findByAccountIdAndDebtIdAndId(command.accountId(), command.debtId(), claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent debt payment resource is missing."));
            requireOwnFinancialAccount(access, replayed, replayed.paymentDate());
            Debt debt = debtRepository.findByAccountIdAndId(command.accountId(), command.debtId()).orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
            return new RegisterDebtPaymentResponse(toPaymentResponse(replayed), toDebtResponse(debt));
        }
        Debt debt = lockDebtForAdjustment(command.accountId(), command.debtId());
        DebtPayment payment = requireAdjustablePayment(command.accountId(), command.debtId(), command.paymentId());
        requireOwnFinancialAccount(access, payment, payment.paymentDate());
        requireOwnFinancialAccount(access, payment, command.paymentDate());
        String paymentMethodAction = command.resolvedPaymentMethodAction();
        if (!java.util.Set.of("KEEP", "CHANGE", "REMOVE").contains(paymentMethodAction)) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_METHOD_ACTION_INVALID", "La acción del medio de pago debe ser conservar, cambiar o retirar.");
        }
        var reconciledExpense = expenseReconciliationPort.findByPayment(command.accountId(), command.paymentId());
        var generatedExpense = debtPaymentExpenseQueryPort == null ? java.util.Optional.<ExpenseResponse>empty()
                : debtPaymentExpenseQueryPort.findActiveExpenseForDebtPayment(command.accountId(), command.paymentId());
        if ("REMOVE".equals(paymentMethodAction) && (reconciledExpense.isPresent() || generatedExpense.isPresent())) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_METHOD_REMOVE_NOT_ALLOWED", "No se puede retirar el medio de pago mientras el pago tenga un gasto asociado.");
        }
        Long effectivePaymentMethodId = "CHANGE".equals(paymentMethodAction) ? command.paymentMethodId()
                : "KEEP".equals(paymentMethodAction) ? payment.paymentMethodId() : null;
        if ("CHANGE".equals(paymentMethodAction)) {
            var facts = cashSupport == null ? null : cashSupport.lockPaymentMethod(command.accountId(), effectivePaymentMethodId).orElse(null);
            if (facts == null || !"ACTIVE".equals(facts.status())) {
                throw new BusinessRuleViolationException("DEBT_PAYMENT_METHOD_INVALID", "El medio de pago debe pertenecer a la cuenta y estar activo.");
            }
            if (ownership != null && access.membership().role() != com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN) {
                ownership.requireOwnedByMember(command.accountId(), effectivePaymentMethodId, command.paymentDate(), access.membership().participantId(), DebtCapitalMovementUseCase.FORBIDDEN_CODE);
            }
        }
        requireRevertible(debt);

        Debt reverted = revert(debt, payment);
        DebtPayment updatedPayment = payment.update(
                command.paymentType(),
                command.capitalAmount(),
                command.interestAmount(),
                command.paymentDate(),
                command.notes(),
                effectivePaymentMethodId
        );
        Debt updatedDebt = reverted.applyPayment(updatedPayment.capitalAmount());
        DebtPayment savedPayment = paymentRepository.save(updatedPayment);
        Debt savedDebt = debtRepository.save(updatedDebt);
        debtPaymentExpenseSyncPort.synchronizeExpenseForDebtPayment(
                savedPayment.accountId(),
                savedPayment.id(),
                payment.amount(),
                savedPayment.amount(),
                savedPayment.paymentDate(),
                "REMOVE".equals(paymentMethodAction) ? null : effectivePaymentMethodId,
                command.expenseDescription()
        );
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
        if (audit != null) audit.record(new AuditEvent("DEBT_PAYMENT_UPDATED", "DEBT_PAYMENT", savedPayment.id(), savedPayment.accountId(),
                currentUser().userId(), currentUser().participantId(), Map.of(), paymentSnapshot(payment), paymentSnapshot(savedPayment)));
        complete(claim, ResourceType.DEBT_PAYMENT, savedPayment.id());
        return new RegisterDebtPaymentResponse(toPaymentResponse(savedPayment), toDebtResponse(savedDebt));
    }

    @Override
    @Transactional
    public void cancelDebtPayment(Long accountId, Long debtId, Long paymentId) {
        com.easyfinance.accounts.application.service.AccountAccess access = authorize(accountId);
        var claim = claim(IdempotentOperation.CANCEL_DEBT_PAYMENT, Map.of("accountId", accountId, "debtId", debtId, "paymentId", paymentId), accountId);
        if (claim != null && claim.replay()) {
            DebtPayment replayed = paymentRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, claim.resourceId())
                    .orElseThrow(() -> new IllegalStateException("Idempotent debt payment resource is missing."));
            requireOwnFinancialAccount(access, replayed, replayed.paymentDate());
            return;
        }
        Debt debt = lockDebtForAdjustment(accountId, debtId);
        DebtPayment payment = requireAdjustablePayment(accountId, debtId, paymentId);
        requireOwnFinancialAccount(access, payment, payment.paymentDate());
        if (expenseReconciliationPort.findByPayment(accountId, paymentId).isPresent()) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_RECONCILED_CANCEL_NOT_ALLOWED",
                    "The debt payment is reconciled with an expense. Unlink the reconciliation before cancelling it."
            );
        }
        requireRevertible(debt);

        Debt reverted = revert(debt, payment);
        DebtPayment cancelled = payment.cancel();
        paymentRepository.save(cancelled);
        Debt savedDebt = debtRepository.save(reverted);
        if (savedDebt.originExpenseId() != null || savedDebt.includeInBudget()) {
            if (savedDebt.includeInBudget()) {
                if (savedDebt.isInterestOnly()) {
                    budgetDebtImpactPort.createInterestOnlyBudgetPlan(new com.easyfinance.budgets.application.command.CreateInterestOnlyBudgetPlanCommand(
                            savedDebt.accountId(), savedDebt.id(), savedDebt.participantId(), savedDebt.name(), savedDebt.budgetCategoryId(),
                            com.easyfinance.shared.domain.Money.cop(savedDebt.expectedInterest()), payment.paymentDate()));
                } else {
                    budgetDebtImpactPort.createImpactsForManualDebt(new com.easyfinance.budgets.application.command.CreateManualDebtBudgetPlanCommand(
                            savedDebt.accountId(), savedDebt.id(), savedDebt.participantId(), savedDebt.name(), savedDebt.budgetCategoryId(),
                            savedDebt.installmentCount(), savedDebt.installmentAmount(), savedDebt.startDate(), payment.paymentDate()));
                }
            }
        }
        if (savedDebt.isInterestOnly() && savedDebt.includeInBudget()) {
            budgetDebtImpactPort.refreshInterestOnlyBudgetPlan(savedDebt.accountId(), savedDebt.id(),
                    com.easyfinance.shared.domain.Money.cop(savedDebt.expectedInterest()));
        }
        debtPaymentExpenseSyncPort.cancelExpenseForDebtPayment(accountId, paymentId);
        if (audit != null) audit.record(new AuditEvent("DEBT_PAYMENT_CANCELLED", "DEBT_PAYMENT", paymentId, accountId,
                currentUser().userId(), currentUser().participantId(), Map.of(), paymentSnapshot(payment), paymentSnapshot(cancelled)));
        complete(claim, ResourceType.DEBT_PAYMENT, paymentId);
    }

    /**
     * A reconciled payment supports the reconciliation (amounts, split, type and date are part of what the user
     * confirmed), so only its notes may change. Any other difference is rejected: unlink first.
     */
    private RegisterDebtPaymentResponse updateReconciledPaymentNotes(Debt debt, DebtPayment payment, UpdateDebtPaymentCommand command,
                                                                       IdempotencyService.Claim claim) {
        boolean sameFinancialData = payment.paymentType() == command.paymentType()
                && payment.capitalAmount().amount().compareTo(command.capitalAmount().amount()) == 0
                && payment.interestAmount().amount().compareTo(command.interestAmount().amount()) == 0
                && payment.paymentDate().equals(command.paymentDate());
        if (!sameFinancialData) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_RECONCILED_FINANCIAL_EDIT_NOT_ALLOWED",
                    "The debt payment is reconciled with an expense. Unlink the reconciliation before changing its financial data."
            );
        }
        DebtPayment saved = paymentRepository.save(payment.update(
                payment.paymentType(), payment.capitalAmount(), payment.interestAmount(), payment.paymentDate(), command.notes()
        ));
        if (audit != null) audit.record(new AuditEvent("DEBT_PAYMENT_UPDATED", "DEBT_PAYMENT", saved.id(), saved.accountId(),
                currentUser().userId(), currentUser().participantId(), Map.of(), paymentSnapshot(payment), paymentSnapshot(saved)));
        complete(claim, ResourceType.DEBT_PAYMENT, saved.id());
        return new RegisterDebtPaymentResponse(toPaymentResponse(saved), toDebtResponse(debt));
    }

    private Debt revert(Debt debt, DebtPayment payment) {
        Debt reverted = debt.revertPayment(payment.capitalAmount());
        if (debt.originExpenseId() != null || debt.includeInBudget()) {
            budgetDebtImpactPort.revertDebtPaymentFromImpacts(debt.accountId(), debt.id(), debt.isInterestOnly() ? payment.interestAmount() : payment.amount());
        }
        return reverted;
    }

    private com.easyfinance.accounts.application.service.AccountAccess authorize(Long accountId) {
        return accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, currentUser().participantId());
    }

    /** Only payments with their own payment method (EF-09) move a financial account by themselves; expense-backed payments follow the expense rules. */
    private void requireOwnFinancialAccount(com.easyfinance.accounts.application.service.AccountAccess access, DebtPayment payment, java.time.LocalDate date) {
        if (ownership == null || payment.paymentMethodId() == null || access.membership().role() == com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        ownership.requireOwnedByMember(payment.accountId(), payment.paymentMethodId(), date, access.membership().participantId(), DebtCapitalMovementUseCase.FORBIDDEN_CODE);
    }

    private Debt lockDebtForAdjustment(Long accountId, Long debtId) {
        Debt debt = debtRepository.findByAccountIdAndIdForUpdate(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        consistencyGuard.requireConsistent(debt);
        return debt;
    }

    private DebtPayment requireAdjustablePayment(Long accountId, Long debtId, Long paymentId) {
        DebtPayment payment = paymentRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, paymentId)
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_NOT_FOUND", "Debt payment was not found."));
        if (payment.status() != DebtPaymentStatus.ACTIVE) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_NOT_ACTIVE", "Debt payment is already cancelled.");
        }
        return payment;
    }

    private static void requireRevertible(Debt debt) {
        if (debt.state() == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("DEBT_CANCELLED", "Debt is cancelled.");
        }
        if (debt.state() == DebtState.PAID && debt.originExpenseId() != null) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_REVERT_NOT_SUPPORTED",
                    "Payments that settled an installment debt linked to budgets cannot be edited or deleted."
            );
        }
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

    private IdempotencyService.Claim claim(IdempotentOperation operation, Object request, Long accountId) {
        if (idempotency == null || RequestIdempotencyContext.key() == null) return null;
        return idempotency.claim(accountId, operation, RequestIdempotencyContext.key(), RequestHash.of(request), currentUser().userId());
    }

    private void complete(IdempotencyService.Claim claim, ResourceType type, Long id) {
        if (claim != null) idempotency.complete(claim, type, id);
    }

    private DebtPaymentResponse toPaymentResponse(DebtPayment payment) {
        Long effectivePaymentMethodId = payment.paymentMethodId();
        ExpenseResponse associatedExpense = null;
        if (effectivePaymentMethodId == null && payment.id() != null) {
            associatedExpense = expenseReconciliationPort.findByPayment(payment.accountId(), payment.id())
                    .or(() -> debtPaymentExpenseQueryPort == null ? java.util.Optional.empty() : debtPaymentExpenseQueryPort.findActiveExpenseForDebtPayment(payment.accountId(), payment.id()))
                    .orElse(null);
            if (associatedExpense != null) effectivePaymentMethodId = associatedExpense.paymentMethodId();
        } else if (payment.id() != null) {
            associatedExpense = expenseReconciliationPort.findByPayment(payment.accountId(), payment.id())
                    .or(() -> debtPaymentExpenseQueryPort == null ? java.util.Optional.empty() : debtPaymentExpenseQueryPort.findActiveExpenseForDebtPayment(payment.accountId(), payment.id()))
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
                false,
                payment.cashflowTreatment().name(),
                payment.id() == null ? null : expenseReconciliationPort.findByPayment(payment.accountId(), payment.id()).map(com.easyfinance.expenses.application.response.ExpenseResponse::id).orElse(null),
                null,
                effectivePaymentMethodId,
                associatedExpense == null ? null : associatedExpense.description()
        );
    }

    private DebtResponse toDebtResponse(Debt debt) {
        return debtResponseAssembler.toResponse(debt);
    }
}
