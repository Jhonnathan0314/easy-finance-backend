package com.easyfinance.expenses.entrypoint.rest.dto;

import java.math.BigDecimal;

public record InstallmentDebtSummaryDto(
        Long debtId,
        String debtState,
        BigDecimal originalCapital,
        BigDecimal amortizedCapital,
        BigDecimal pendingCapital,
        BigDecimal interestPaid,
        boolean consistent
) {
}
