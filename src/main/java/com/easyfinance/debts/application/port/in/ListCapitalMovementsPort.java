package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;

import java.util.List;

public interface ListCapitalMovementsPort {

    List<DebtCapitalMovementResponse> listCapitalMovements(Long accountId, Long debtId);
}
