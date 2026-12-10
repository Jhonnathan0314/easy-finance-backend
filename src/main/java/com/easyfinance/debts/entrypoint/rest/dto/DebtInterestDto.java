package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;

@Schema(description = "Interest block of an INTEREST_ONLY debt (informative; never generates movements). Rates are fractions (0.12 = 12 %).")
public record DebtInterestDto(
        @Schema(description = "Current balance x periodic rate, COP scale 2 HALF_UP.") BigDecimal expectedInterestPerPeriod,
        @Schema(description = "Periodic rate x 12 (fraction, 6 decimals).") BigDecimal nominalAnnualRate,
        @Schema(description = "(1 + periodic rate)^12 - 1 (fraction, 6 decimals).") BigDecimal effectiveAnnualRate,
        @Schema(description = "Sum of interest of ACTIVE payments.") BigDecimal interestPaidTotal,
        long interestPaymentsCount,
        LocalDate lastInterestPaymentDate
) {
}
