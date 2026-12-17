package com.easyfinance.expenses.application.port.in;

import com.easyfinance.expenses.application.response.ExpenseResponse;
import java.util.Optional;

public interface DebtPaymentExpenseQueryPort {

    boolean hasActiveExpenseForDebtPayment(Long accountId, Long debtPaymentId);

    default Optional<ExpenseResponse> findActiveExpenseForDebtPayment(Long accountId, Long debtPaymentId) {
        return Optional.empty();
    }
}
