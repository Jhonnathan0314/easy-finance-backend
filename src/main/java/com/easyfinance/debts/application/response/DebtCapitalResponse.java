package com.easyfinance.debts.application.response;

import java.math.BigDecimal;

/** Capital block of an INTEREST_ONLY debt. {@code consistent} verifies the invariants against the stored totals. */
public record DebtCapitalResponse(
        BigDecimal initialPrincipal,
        BigDecimal additionalDisbursementsTotal,
        BigDecimal totalDisbursed,
        BigDecimal capitalAmortized,
        BigDecimal pendingCapital,
        boolean consistent
) {
}
