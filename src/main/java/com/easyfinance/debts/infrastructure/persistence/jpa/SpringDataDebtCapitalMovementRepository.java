package com.easyfinance.debts.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SpringDataDebtCapitalMovementRepository extends JpaRepository<DebtCapitalMovementJpaEntity, Long> {

    List<DebtCapitalMovementJpaEntity> findByAccountIdAndDebtIdOrderByIdAsc(Long accountId, Long debtId);

    Optional<DebtCapitalMovementJpaEntity> findByAccountIdAndDebtIdAndId(Long accountId, Long debtId, Long id);

    Optional<DebtCapitalMovementJpaEntity> findByAccountIdAndDebtIdAndIdempotencyKey(Long accountId, Long debtId, String idempotencyKey);
}
