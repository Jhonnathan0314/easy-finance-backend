package com.easyfinance.budgets.application.port.in;

import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.shared.domain.Money;

public interface BudgetDebtImpactPort {
    void createImpactsForInstallmentDebt(CreateDebtBudgetImpactsCommand command);

    void applyDebtPaymentToImpacts(ApplyDebtPaymentImpactCommand command);

    void revertDebtPaymentFromImpacts(Long accountId, Long debtId, Money amount);

    void cancelActiveImpactsForDebt(Long accountId, Long debtId);

    /** True when the debt has (or had) budget impacts in any status. EF-03 does not reconcile such debts. */
    boolean hasImpactsForDebt(Long accountId, Long debtId);
}
