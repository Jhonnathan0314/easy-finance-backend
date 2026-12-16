package com.easyfinance.budgets.application.port.in;

import com.easyfinance.budgets.application.command.ApplyDebtPaymentImpactCommand;
import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.command.CreateManualDebtBudgetPlanCommand;
import com.easyfinance.budgets.application.command.CreateInterestOnlyBudgetPlanCommand;
import com.easyfinance.shared.domain.Money;

public interface BudgetDebtImpactPort {
    void createImpactsForInstallmentDebt(CreateDebtBudgetImpactsCommand command);

    default void createImpactsForManualDebt(CreateManualDebtBudgetPlanCommand command) {
        // Backward-compatible default for isolated test adapters; production uses BudgetManagementUseCase.
    }

    default void createInterestOnlyBudgetPlan(CreateInterestOnlyBudgetPlanCommand command) {
        // Backward-compatible default for isolated test adapters.
    }

    void applyDebtPaymentToImpacts(ApplyDebtPaymentImpactCommand command);

    void revertDebtPaymentFromImpacts(Long accountId, Long debtId, Money amount);

    default void cancelFutureImpactsForDebt(Long accountId, Long debtId, java.time.LocalDate effectiveDate) { }

    default void materializeInterestOnlyForBudget(Long accountId, Integer year, Integer month) { }

    default void materializeInterestOnlyForDebt(Long accountId, Long debtId) { }

    default void refreshInterestOnlyBudgetPlan(Long accountId, Long debtId, Money expectedInterest) { }

    void cancelActiveImpactsForDebt(Long accountId, Long debtId);

    /** True when the debt has (or had) budget impacts in any status. EF-03 does not reconcile such debts. */
    boolean hasImpactsForDebt(Long accountId, Long debtId);
}
