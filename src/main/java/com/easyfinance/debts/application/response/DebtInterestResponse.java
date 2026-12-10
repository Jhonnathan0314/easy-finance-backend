package com.easyfinance.debts.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Interest block of an INTEREST_ONLY debt. The expected interest is informative and never generates movements. */
public record DebtInterestResponse(
        BigDecimal expectedInterestPerPeriod,
        BigDecimal nominalAnnualRate,
        BigDecimal effectiveAnnualRate,
        BigDecimal interestPaidTotal,
        long interestPaymentsCount,
        LocalDate lastInterestPaymentDate
) {
}
