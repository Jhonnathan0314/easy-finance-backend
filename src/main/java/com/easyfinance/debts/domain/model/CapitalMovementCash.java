package com.easyfinance.debts.domain.model;

/**
 * Cash data of a capital movement (EF-09). CASH_INFLOW carries the payment method that received the money and the participant; NONE may declare why there is
 * no cash effect (and, when the loan was already recorded as an income, a reference to that income). Empty for the legacy movements.
 */
public record CapitalMovementCash(Long paymentMethodId, Long participantId, CapitalMovementNoneReason noneReason, Long incomeReferenceId) {

    public static final CapitalMovementCash EMPTY = new CapitalMovementCash(null, null, null, null);

    public boolean isEmpty() {
        return paymentMethodId == null && participantId == null && noneReason == null && incomeReferenceId == null;
    }
}
