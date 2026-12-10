package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.debts.application.command.RegisterCapitalMovementCommand;
import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.ListCapitalMovementsPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.application.port.out.DebtCapitalMovementRepositoryPort;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * Capital movements of INTEREST_ONLY debts (EF-05). Both write operations hold the pessimistic lock of the debt, use the
 * same authorization as registering payments, and write the audit event in the same transaction. They never create
 * expenses, incomes or cash movements.
 */
@Service
public class DebtCapitalMovementUseCase implements RegisterCapitalMovementPort, ListCapitalMovementsPort, CancelCapitalMovementPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final DebtRepositoryPort debtRepository;
    private final DebtCapitalMovementRepositoryPort movementRepository;
    private final DebtCapitalMovementRecorder recorder;
    private final DebtResponseAssembler debtResponseAssembler;
    private final InterestOnlyConsistencyGuard consistencyGuard;

    public DebtCapitalMovementUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository,
            DebtCapitalMovementRepositoryPort movementRepository,
            DebtCapitalMovementRecorder recorder,
            DebtResponseAssembler debtResponseAssembler,
            InterestOnlyConsistencyGuard consistencyGuard
    ) {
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
        accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), user.participantId());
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
                command.datePrecision(), command.cashEffect(), command.notes(), idempotencyKey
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
        Debt updated = debt.increaseCapital(movement.amount());
        Debt savedDebt = debtRepository.save(updated);
        DebtCapitalMovement saved = recorder.register(user, movement, debt.totalAmount().amount(), savedDebt.totalAmount().amount());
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
        accountAuthorizationService.requireActiveMemberForActiveAccount(accountId, user.participantId());
        Debt debt = lockDebt(accountId, debtId);
        debt.ensureInterestOnly();
        consistencyGuard.requireConsistent(debt);
        DebtCapitalMovement movement = movementRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, movementId)
                .orElseThrow(() -> new NotFoundException("DEBT_CAPITAL_MOVEMENT_NOT_FOUND", "Capital movement was not found."));
        DebtCapitalMovement cancelled = movement.cancel();
        Debt savedDebt = debtRepository.save(debt.decreaseCapital(movement.amount()));
        BigDecimal before = debt.totalAmount().amount();
        recorder.cancel(user, cancelled, before, savedDebt.totalAmount().amount());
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
