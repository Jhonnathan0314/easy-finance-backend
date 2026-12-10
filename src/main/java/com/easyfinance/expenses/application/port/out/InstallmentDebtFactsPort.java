package com.easyfinance.expenses.application.port.out;

import com.easyfinance.expenses.domain.model.InstallmentDebtFacts;

import java.util.Collection;
import java.util.Map;

/** EF-04: read-only batch access to the debts (and the capital/interest of their ACTIVE payments) of installment purchases. */
public interface InstallmentDebtFactsPort {

    /**
     * Single grouped query (no N+1). The result is keyed by origin expense id; expenses without debt are absent.
     * Only payments in status ACTIVE are added up.
     */
    Map<Long, InstallmentDebtFacts> findByOriginExpenseIds(Long accountId, Collection<Long> expenseIds);
}
