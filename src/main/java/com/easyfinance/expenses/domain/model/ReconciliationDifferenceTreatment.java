package com.easyfinance.expenses.domain.model;

/**
 * Explicit decision about the monetary difference between a reconciled expense and its debt payment (EF-03).
 * <ul>
 *   <li>{@link #PAYMENT_ONLY}: the debt payment is the real cash outflow. Any expense excess is a recording difference.</li>
 *   <li>{@link #PAYMENT_PLUS_EXCESS}: the positive difference (expense - payment) was really paid and stays as an
 *   additional cash outflow on the expense date. Only valid when the expense is greater than the payment.</li>
 * </ul>
 */
public enum ReconciliationDifferenceTreatment {
    PAYMENT_ONLY,
    PAYMENT_PLUS_EXCESS
}
