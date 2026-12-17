package com.easyfinance.expenses.application.port.in;

import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public interface DebtPaymentExpenseSyncPort {

    /** Updates amount and date of the active expense associated with a debt payment, if any. */
    void updateExpenseForDebtPayment(Long accountId, Long debtPaymentId, Money amount, LocalDate expenseDate);

    /** Synchronizes both the technical expense and the reconciled original, preserving any real excess. */
    default void synchronizeExpenseForDebtPayment(Long accountId, Long debtPaymentId, Money previousAmount,
                                                  Money amount, LocalDate expenseDate, Long paymentMethodId,
                                                  String expenseDescription) {
        updateExpenseForDebtPayment(accountId, debtPaymentId, amount, expenseDate);
    }

    /** Cancels the active expense associated with a debt payment, if any. */
    void cancelExpenseForDebtPayment(Long accountId, Long debtPaymentId);
}
