package com.easyfinance.debts.domain.model;

/** Explicit decision about the difference between a reconciled expense and its debt payment (EF-03). */
public enum ReconciliationDifferenceTreatment {
    /** The debt payment is the real cash outflow; an expense excess is only a recording difference. */
    PAYMENT_ONLY,
    /** The positive difference (expense - payment) was really paid and stays as extra cash outflow (expense date). */
    PAYMENT_PLUS_EXCESS
}
