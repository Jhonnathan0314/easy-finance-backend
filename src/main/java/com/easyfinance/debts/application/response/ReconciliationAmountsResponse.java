package com.easyfinance.debts.application.response;

import com.easyfinance.debts.domain.model.ReconciliationAmounts;

import java.math.BigDecimal;

public record ReconciliationAmountsResponse(
        BigDecimal coveredAmount,
        BigDecimal cashOutflowAmount,
        BigDecimal excessCashAmount,
        BigDecimal recordDifferenceAmount,
        BigDecimal paymentAboveExpenseAmount,
        BigDecimal cashDuplicateRemovedAmount
) {
    public static ReconciliationAmountsResponse from(ReconciliationAmounts amounts) {
        return new ReconciliationAmountsResponse(
                amounts.coveredAmount(),
                amounts.cashOutflowAmount(),
                amounts.excessCashAmount(),
                amounts.recordDifferenceAmount(),
                amounts.paymentAboveExpenseAmount(),
                amounts.cashDuplicateRemovedAmount()
        );
    }
}
