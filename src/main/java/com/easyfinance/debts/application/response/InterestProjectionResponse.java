package com.easyfinance.debts.application.response;

import java.math.BigDecimal;

/** Read-only simulation. It does not project a settlement date nor remaining instalments. */
public record InterestProjectionResponse(
        BigDecimal currentBalance,
        BigDecimal periodicInterestRate,
        BigDecimal expectedInterest,
        BigDecimal extraCapital,
        BigDecimal balanceAfter,
        BigDecimal expectedInterestAfter,
        BigDecimal monthlySaving
) {
}
