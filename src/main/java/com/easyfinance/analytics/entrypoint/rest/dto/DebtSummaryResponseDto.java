package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

public record DebtSummaryResponseDto(
        Long accountId,
        @Schema(description = "Debts ACTIVE NOW (current state at the time of the request).")
        Long activeDebtsCount,
        @Schema(description = "Debts PAID NOW (current state at the time of the request).")
        Long paidDebtsCount,
        @Schema(description = "Debts CANCELLED NOW (current state at the time of the request).")
        Long cancelledDebtsCount,
        @Schema(description = "Current total_amount of the non-cancelled debts (includes additional disbursements of INTEREST_ONLY debts whenever they were registered).")
        BigDecimal totalDebtAmount,
        @Schema(description = "Sum of remainingAmount of the ACTIVE debts. CURRENT balance (point-in-time at the moment the response is generated), NOT the balance at the close of the queried period. It does not change with the queried month/range and is not reconstructed historically.")
        BigDecimal totalRemainingBalance,
        @Schema(description = "Sum of all ACTIVE payments of non-cancelled debts (cumulative, all dates).")
        BigDecimal totalPaidAmount,
        Long manualDebtsCount,
        Long installmentExpenseDebtsCount
) {
}
