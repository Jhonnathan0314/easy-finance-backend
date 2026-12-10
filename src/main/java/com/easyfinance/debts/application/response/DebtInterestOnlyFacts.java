package com.easyfinance.debts.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Totals over ACTIVE payments and ACTIVE capital movements of one debt. */
public record DebtInterestOnlyFacts(
        BigDecimal interestPaidTotal,
        long interestPaymentsCount,
        LocalDate lastInterestPaymentDate,
        BigDecimal capitalAmortized,
        BigDecimal initialPrincipal,
        BigDecimal additionalDisbursementsTotal
) {
}
