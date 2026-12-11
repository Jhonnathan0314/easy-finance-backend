package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;

/** {@code periodStart/periodEnd}: full range of the cycle, only for groupBy=CYCLE (null otherwise). */
public record CashflowItem(
        String period,
        BigDecimal totalIncome,
        BigDecimal simpleExpenseOutflow,
        BigDecimal debtPaymentOutflow,
        BigDecimal totalOutflow,
        BigDecimal netCashflow,
        LocalDate periodStart,
        LocalDate periodEnd
) {
    public CashflowItem(String period, BigDecimal totalIncome, BigDecimal simpleExpenseOutflow, BigDecimal debtPaymentOutflow, BigDecimal totalOutflow, BigDecimal netCashflow) {
        this(period, totalIncome, simpleExpenseOutflow, debtPaymentOutflow, totalOutflow, netCashflow, null, null);
    }

    public CashflowItem withRange(LocalDate start, LocalDate end) {
        return new CashflowItem(period, totalIncome, simpleExpenseOutflow, debtPaymentOutflow, totalOutflow, netCashflow, start, end);
    }
}
