package com.easyfinance.expenses.application.response;

import java.math.BigDecimal;

/** EF-04: capital/interest summary of the debt of an installment purchase (pendingCapital is the persisted debt balance). */
public record InstallmentDebtSummaryResponse(
        Long debtId,
        String debtState,
        BigDecimal originalCapital,
        BigDecimal amortizedCapital,
        BigDecimal pendingCapital,
        BigDecimal interestPaid,
        boolean consistent
) {
}
