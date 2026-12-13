package com.easyfinance.shared.application;

import java.time.LocalDate;

/**
 * EF-11: creating, closing or reassigning a payment method -> financial account link must not silently move installment debts, card liabilities, statements or the opening composition of a credit card
 * that already has history. 409 {@code PAYMENT_METHOD_LINK_REFERENCED_BY_CARD} (details: counts / card ids) when the change affects them; nothing is rejected when no card data is affected (EF-08 behaviour).
 */
public interface CardLinkGuardPort {

    String CODE = "PAYMENT_METHOD_LINK_REFERENCED_BY_CARD";

    /** newFinancialAccountId null = the link is removed. effectiveFrom = first day the change takes effect. */
    void requireLinkChangeAllowed(Long accountId, Long paymentMethodId, Long newFinancialAccountId, LocalDate effectiveFrom);
}
