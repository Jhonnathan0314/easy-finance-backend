package com.easyfinance.debts.application.response;

import java.math.BigDecimal;

/** Differences between the expense and the payment. amountDifference and daysDifference are signed (expense - payment). */
public record ReconciliationDifferencesResponse(
        BigDecimal amountDifference,
        long daysDifference,
        boolean monthDifferent,
        boolean participantDifferent,
        boolean paymentMethodDifferent
) {
}
