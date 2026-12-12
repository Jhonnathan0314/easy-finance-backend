package com.easyfinance.debts.infrastructure.persistence;

import com.easyfinance.debts.application.port.out.DebtCapitalMovementRepositoryPort;
import com.easyfinance.debts.domain.model.CapitalMovementCash;
import com.easyfinance.debts.domain.model.CapitalMovementCashEffect;
import com.easyfinance.debts.domain.model.CapitalMovementNoneReason;
import com.easyfinance.debts.domain.model.CapitalMovementDatePrecision;
import com.easyfinance.debts.domain.model.CapitalMovementStatus;
import com.easyfinance.debts.domain.model.CapitalMovementType;
import com.easyfinance.debts.domain.model.DebtCapitalMovement;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtCapitalMovementJpaEntity;
import com.easyfinance.debts.infrastructure.persistence.jpa.SpringDataDebtCapitalMovementRepository;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class JpaDebtCapitalMovementRepositoryAdapter implements DebtCapitalMovementRepositoryPort {

    private final SpringDataDebtCapitalMovementRepository repository;

    public JpaDebtCapitalMovementRepositoryAdapter(SpringDataDebtCapitalMovementRepository repository) {
        this.repository = repository;
    }

    @Override
    public DebtCapitalMovement save(DebtCapitalMovement movement) {
        DebtCapitalMovementJpaEntity entity = movement.id() == null
                ? new DebtCapitalMovementJpaEntity()
                : repository.findByAccountIdAndDebtIdAndId(movement.accountId(), movement.debtId(), movement.id())
                .orElseThrow(() -> new NotFoundException("DEBT_CAPITAL_MOVEMENT_NOT_FOUND", "Capital movement was not found."));
        entity.setAccountId(movement.accountId());
        entity.setDebtId(movement.debtId());
        entity.setMovementType(movement.movementType().name());
        entity.setAmount(movement.amount().amount());
        entity.setCurrency(movement.amount().currency().name());
        entity.setMovementDate(movement.movementDate());
        entity.setDatePrecision(movement.datePrecision().name());
        entity.setCashEffect(movement.cashEffect().name());
        entity.setStatus(movement.status().name());
        entity.setNotes(movement.notes());
        entity.setIdempotencyKey(movement.idempotencyKey());
        entity.setPaymentMethodId(movement.cash().paymentMethodId());
        entity.setParticipantId(movement.cash().participantId());
        entity.setCashNoneReason(movement.cash().noneReason() == null ? null : movement.cash().noneReason().name());
        entity.setCashReferenceKind(movement.cash().incomeReferenceId() == null ? null : "EF_INCOME");
        entity.setCashReferenceId(movement.cash().incomeReferenceId());
        return toDomain(repository.saveAndFlush(entity));
    }

    @Override
    public List<DebtCapitalMovement> findByAccountIdAndDebtId(Long accountId, Long debtId) {
        return repository.findByAccountIdAndDebtIdOrderByIdAsc(accountId, debtId).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<DebtCapitalMovement> findByAccountIdAndDebtIdAndId(Long accountId, Long debtId, Long movementId) {
        return repository.findByAccountIdAndDebtIdAndId(accountId, debtId, movementId).map(this::toDomain);
    }

    @Override
    public Optional<DebtCapitalMovement> findByAccountIdAndDebtIdAndIdempotencyKey(Long accountId, Long debtId, String idempotencyKey) {
        return repository.findByAccountIdAndDebtIdAndIdempotencyKey(accountId, debtId, idempotencyKey).map(this::toDomain);
    }

    private DebtCapitalMovement toDomain(DebtCapitalMovementJpaEntity e) {
        return DebtCapitalMovement.restore(
                e.getId(), e.getAccountId(), e.getDebtId(), CapitalMovementType.valueOf(e.getMovementType()),
                new Money(e.getAmount(), CurrencyCode.valueOf(e.getCurrency())), e.getMovementDate(),
                CapitalMovementDatePrecision.valueOf(e.getDatePrecision()), CapitalMovementCashEffect.valueOf(e.getCashEffect()),
                CapitalMovementStatus.valueOf(e.getStatus()), e.getNotes(), e.getCreatedAt(), e.getIdempotencyKey(),
                new CapitalMovementCash(e.getPaymentMethodId(), e.getParticipantId(),
                        e.getCashNoneReason() == null ? null : CapitalMovementNoneReason.valueOf(e.getCashNoneReason()), e.getCashReferenceId())
        );
    }
}
