package com.easyfinance.debts.application.port.in;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.debts.application.command.ReconcileExpenseRequestData;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPayment;
import com.easyfinance.shared.application.CurrentUser;

/**
 * Internal port used while registering a payment: links the selected existing expense to the payment that was just
 * saved, inside the caller's transaction and under the caller's debt lock.
 */
public interface ReconcileNewDebtPaymentPort {

    /** Validates what can be validated before anything is persisted (fails fast, no side effects). */
    void validateBeforeRegistration(Debt lockedDebt, ReconcileExpenseRequestData data);

    void reconcileRegisteredPayment(CurrentUser user, AccountAccess access, Debt lockedDebt, DebtPayment savedPayment, ReconcileExpenseRequestData data);
}
