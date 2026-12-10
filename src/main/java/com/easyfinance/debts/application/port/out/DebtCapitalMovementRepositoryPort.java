package com.easyfinance.debts.application.port.out;

import com.easyfinance.debts.domain.model.DebtCapitalMovement;

import java.util.List;
import java.util.Optional;

public interface DebtCapitalMovementRepositoryPort {

    DebtCapitalMovement save(DebtCapitalMovement movement);

    List<DebtCapitalMovement> findByAccountIdAndDebtId(Long accountId, Long debtId);

    Optional<DebtCapitalMovement> findByAccountIdAndDebtIdAndId(Long accountId, Long debtId, Long movementId);

    Optional<DebtCapitalMovement> findByAccountIdAndDebtIdAndIdempotencyKey(Long accountId, Long debtId, String idempotencyKey);
}
