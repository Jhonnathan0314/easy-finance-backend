package com.easyfinance.debts.entrypoint.rest.dto;

import java.math.BigDecimal;

public record ReconciliationAmountsDto(
        BigDecimal coveredAmount,
        BigDecimal cashOutflowAmount,
        BigDecimal excessCashAmount,
        BigDecimal recordDifferenceAmount,
        BigDecimal paymentAboveExpenseAmount,
        BigDecimal cashDuplicateRemovedAmount
) {
}
