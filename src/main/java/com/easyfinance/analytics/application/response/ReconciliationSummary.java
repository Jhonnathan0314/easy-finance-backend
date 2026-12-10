package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;

/**
 * Informational figures about EF-03 reconciliations (expense reconciled with a debt payment). Every amount is
 * non-negative and each one has a single meaning, so amounts of opposite sign are never netted:
 * <ul>
 *   <li>{@code reconciledExpensesAmount}: sum of the amounts of the reconciled expenses (original records), by expense date.</li>
 *   <li>{@code cashDuplicateRemovedAmount}: part of those expenses no longer counted as a separate cash outflow
 *   (expense amount minus the excess that was really paid), by expense date.</li>
 *   <li>{@code excessPaidAmount}: expense excess really paid (PAYMENT_PLUS_EXCESS); counted in cash on the expense date.</li>
 *   <li>{@code recordDifferenceAmount}: expense excess discarded as a recording difference (PAYMENT_ONLY), by expense date.</li>
 *   <li>{@code paymentAboveExpenseAmount}: payment amount above its reconciled expense; kept in cash and debt service, not
 *   created as an expense, by payment date.</li>
 * </ul>
 * Expense-based figures use the attributes (category, payment method, participant) of the original expense.
 */
public record ReconciliationSummary(
        BigDecimal reconciledExpensesAmount,
        BigDecimal cashDuplicateRemovedAmount,
        BigDecimal excessPaidAmount,
        BigDecimal recordDifferenceAmount,
        BigDecimal paymentAboveExpenseAmount
) {
    public static ReconciliationSummary empty() {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        return new ReconciliationSummary(zero, zero, zero, zero, zero);
    }
}
