package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.ListCapitalMovementsPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.application.port.out.DebtCapitalMovementRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtCashSupportPort;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CashReferenceGuardPort;
import com.easyfinance.shared.application.FinancialAccountOwnershipPort;
import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.debts.domain.model.CapitalMovementCash;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.application.service.DebtCapitalMovementRecorder;
import com.easyfinance.debts.application.service.DebtResponseAssembler;
import com.easyfinance.debts.application.service.InterestOnlyConsistencyGuard;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtCapitalMovement;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Capital movements of INTEREST_ONLY debts (EF-05, EF-09). Both write operations hold the account lock (shared) and the pessimistic lock of the debt, use the
 * same authorization as registering payments, and write the audit event in the same transaction. A CASH_INFLOW (EF-09) is the loan received: it becomes a
 * liquidity movement through the views (never an income or an expense); cancelling it reverts that effect (the views only read ACTIVE rows).
 */
@Service
public class DebtCapitalMovementUseCase implements RegisterCapitalMovementPort, ListCapitalMovementsPort, CancelCapitalMovementPort {

    public static final String FORBIDDEN_CODE = "DEBT_FINANCIAL_ACCOUNT_NOT_ALLOWED";

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final DebtRepositoryPort debtRepository;
    private final DebtCapitalMovementRepositoryPort movementRepository;
    private final DebtCapitalMovementRecorder recorder;
    private final DebtResponseAssembler debtResponseAssembler;
    private final InterestOnlyConsistencyGuard consistencyGuard;
    private final DebtCashSupportPort cashSupport;
    private final BusinessClock clock;
    private final FinancialAccountOwnershipPort ownership;
    private final CashReferenceGuardPort referenceGuard;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BudgetDebtImpactPort budgetDebtImpactPort;

    public DebtCapitalMovementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository,
            DebtCapitalMovementRepositoryPort movementRepository,
            DebtCapitalMovementRecorder recorder,
            DebtResponseAssembler debtResponseAssembler,
            InterestOnlyConsistencyGuard consistencyGuard,
            DebtCashSupportPort cashSupport,
            BusinessClock clock,
            FinancialAccountOwnershipPort ownership,
            CashReferenceGuardPort referenceGuard
    ) {
        this.referenceGuard = referenceGuard;
        this.ownership = ownership;
        this.cashSupport = cashSupport;
        this.clock = clock;
        this.consistencyGuard = consistencyGuard;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.debtRepository = debtRepository;
        this.movementRepository = movementRepository;
        this.recorder = recorder;
        this.debtResponseAssembler = debtResponseAssembler;
    }

    @Override
    @Transactional
    public RegisterCapitalMovementResponse registerCapitalMovement(RegisterCapitalMovementCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), user.participantId());
        if (command.movementType() != CapitalMovementType.ADDITIONAL_DISBURSEMENT) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_TYPE_INVALID", "Only ADDITIONAL_DISBURSEMENT movements can be registered.");
        }
        String idempotencyKey = command.idempotencyKey() == null ? null : command.idempotencyKey().trim();
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 100) {
            // Defence in depth: the REST layer already answers 400 VALIDATION_ERROR; nothing is written.
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_IDEMPOTENCY_KEY_REQUIRED", "An idempotency key of 8 to 100 characters is required.");
        }
        Debt debt = lockDebt(command.accountId(), command.debtId());
        debt.ensureInterestOnly();
        DebtCapitalMovement movement = DebtCapitalMovement.additionalDisbursement(
                command.accountId(), command.debtId(), command.amount(), command.movementDate(),
                command.datePrecision(), command.cashEffect(), command.notes(), idempotencyKey,
                command.cash() == null ? CapitalMovementCash.EMPTY : command.cash()
        );
        // Under the debt lock: concurrent requests with the same key are serialized, so the second one always sees the first.
        var existing = movementRepository.findByAccountIdAndDebtIdAndIdempotencyKey(command.accountId(), command.debtId(), idempotencyKey);
        if (existing.isPresent()) {
            if (!existing.get().hasSameContentAs(movement)) {
                throw new ConflictException("CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT", "The idempotency key was already used with a different capital movement.");
            }
            return new RegisterCapitalMovementResponse(DebtCapitalMovementRecorder.toResponse(existing.get()), debtResponseAssembler.toResponse(debt), true);
        }
        consistencyGuard.requireConsistent(debt);
        validateCash(command.accountId(), movement);
        requireOwnFinancialAccount(access, movement);
        Debt updated = debt.increaseCapital(movement.amount());
        Debt savedDebt = debtRepository.save(updated);
        DebtCapitalMovement saved = recorder.register(user, movement, debt.totalAmount().amount(), savedDebt.totalAmount().amount());
        if (savedDebt.includeInBudget() && budgetDebtImpactPort != null) {
            budgetDebtImpactPort.refreshInterestOnlyBudgetPlan(savedDebt.accountId(), savedDebt.id(),
                    com.easyfinance.shared.domain.Money.cop(savedDebt.expectedInterest()));
        }
        return new RegisterCapitalMovementResponse(DebtCapitalMovementRecorder.toResponse(saved), debtResponseAssembler.toResponse(savedDebt));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DebtCapitalMovementResponse> listCapitalMovements(Long accountId, Long debtId) {
        accountAuthorizationService.requireActiveMember(accountId, currentUser().participantId());
        debtRepository.findByAccountIdAndId(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        return movementRepository.findByAccountIdAndDebtId(accountId, debtId).stream().map(DebtCapitalMovementRecorder::toResponse).toList();
    }

    @Override
    @Transactional
    public void cancelCapitalMovement(Long accountId, Long debtId, Long movementId) {
        CurrentUser user = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, user.participantId());
        Debt debt = lockDebt(accountId, debtId);
        debt.ensureInterestOnly();
        consistencyGuard.requireConsistent(debt);
        DebtCapitalMovement movement = movementRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, movementId)
                .orElseThrow(() -> new NotFoundException("DEBT_CAPITAL_MOVEMENT_NOT_FOUND", "Capital movement was not found."));
        DebtCapitalMovement cancelled = movement.cancel();
        requireOwnFinancialAccount(access, movement);
        Debt savedDebt = debtRepository.save(debt.decreaseCapital(movement.amount()));
        BigDecimal before = debt.totalAmount().amount();
        recorder.cancel(user, cancelled, before, savedDebt.totalAmount().amount());
        if (savedDebt.includeInBudget() && budgetDebtImpactPort != null) {
            budgetDebtImpactPort.refreshInterestOnlyBudgetPlan(savedDebt.accountId(), savedDebt.id(),
                    com.easyfinance.shared.domain.Money.cop(savedDebt.expectedInterest()));
        }
    }

    /**
     * EF-09 checks that need the database, under the account lock and the debt row lock, locking the payment method and the financial account FOR SHARE so a
     * concurrent link or opening-balance change cannot invalidate them: payment method usable, participant active, date not in the future and AFTER the opening
     * of the financial account the money lands in (a movement dated on or before an opening balance can never be part of a balance), income reference verified.
     */
    private void validateCash(Long accountId, DebtCapitalMovement movement) {
        CapitalMovementCash cash = movement.cash();
        if (movement.cashEffect() == CapitalMovementCashEffect.CASH_INFLOW) {
            DebtCashSupportPort.PaymentMethodFacts method = cashSupport.lockPaymentMethod(accountId, cash.paymentMethodId()).orElse(null);
            if (method == null || !"ACTIVE".equals(method.status()) || "CREDIT_CARD".equals(method.type())) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_PAYMENT_METHOD_INVALID", "The payment method must be an active, non credit-card method of the account.");
            }
            if (!cashSupport.isActiveMember(accountId, cash.participantId())) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_PARTICIPANT_INVALID", "participantId must be an active participant of the account.");
            }
            LocalDate today = clock.today();
            if (movement.movementDate().isAfter(today)) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DATE_IN_FUTURE", "A cash inflow cannot be dated after today (" + today + ").");
            }
            LocalDate opening = cashSupport.openingDateOfResolvedAccount(accountId, cash.paymentMethodId(), movement.movementDate()).orElse(null);
            if (opening == null && !cashSupport.hasLinkInForce(accountId, cash.paymentMethodId(), movement.movementDate())) {
                opening = cashSupport.earliestOpeningDate(accountId).orElse(null);
            }
            if (opening != null && !movement.movementDate().isAfter(opening)) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_BEFORE_OPENING",
                        "The cash inflow (" + movement.movementDate() + ") must be dated after the opening balance (" + opening + ") of the financial account it enters; register it without cash effect instead.");
            }
        } else if (cash.incomeReferenceId() != null && !cashSupport.activeIncomeExists(accountId, cash.incomeReferenceId())) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_REFERENCE_INVALID", "cashReference must point to an ACTIVE income of the account.");
        } else if (cash.incomeReferenceId() != null && movement.cashEffect() == CapitalMovementCashEffect.NONE) {
            // EF-09 integrity: all the ACTIVE movements (loans and collections) that point to the income cannot add up to more than its amount. Locks the income row
            // FOR UPDATE after the debt row (order: account (shared) -> debt -> income).
            referenceGuard.requireCapacity(accountId, CashReferenceGuardPort.RecordKind.INCOME, cash.incomeReferenceId(), movement.amount().amount(), null);
        }
    }

    /**
     * EF-08 rule (same as incomes): a MEMBER cannot register, nor cancel, a loan received whose money lands in a financial account it does not own (resolved through
     * the payment-method link in force on the movement date). Movements without cash effect, administrators and methods without a linked account are unaffected.
     */
    private void requireOwnFinancialAccount(AccountAccess access, DebtCapitalMovement movement) {
        if (movement.cashEffect() != CapitalMovementCashEffect.CASH_INFLOW || access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        ownership.requireOwnedByMember(movement.accountId(), movement.cash().paymentMethodId(), movement.movementDate(), access.membership().participantId(), FORBIDDEN_CODE);
    }

    private Debt lockDebt(Long accountId, Long debtId) {
        return debtRepository.findByAccountIdAndIdForUpdate(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }
}
