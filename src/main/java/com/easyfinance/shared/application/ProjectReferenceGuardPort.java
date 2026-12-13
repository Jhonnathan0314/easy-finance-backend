package com.easyfinance.shared.application;

import java.math.BigDecimal;
import java.time.LocalDate;

/** EF-13 guard: active project allocations make the economic reference immutable until the allocation is cancelled/replaced. */
public interface ProjectReferenceGuardPort {
    String RECORD_REFERENCED_CODE = "RECORD_REFERENCED_BY_PROJECT";

    void requireExpenseCanChange(Long accountId, Long expenseId, BigDecimal newEconomicCost);

    void requireExpenseUnchanged(Long accountId, Long expenseId, BigDecimal newAmount, LocalDate newDate, Long newPaymentMethodId);

    void requireExpenseNotReconciled(Long accountId, Long expenseId);
}
