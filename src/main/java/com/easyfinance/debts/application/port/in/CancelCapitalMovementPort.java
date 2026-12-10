package com.easyfinance.debts.application.port.in;

public interface CancelCapitalMovementPort {

    void cancelCapitalMovement(Long accountId, Long debtId, Long movementId);
}
