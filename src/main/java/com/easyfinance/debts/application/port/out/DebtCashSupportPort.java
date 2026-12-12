package com.easyfinance.debts.application.port.out;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Facts the EF-09 cash features of debts need from other modules (payment methods, participants, incomes, financial accounts). Every {@code lock*} method takes its
 * row lock FOR SHARE, so it must be called AFTER the account lock and the debt row lock (global lock order: account -> debt -> payment method -> financial account).
 */
public interface DebtCashSupportPort {

    record PaymentMethodFacts(Long id, String type, String status) {
    }

    /** Locks the payment method of the account FOR SHARE and returns its facts; empty when it does not exist in the account. */
    Optional<PaymentMethodFacts> lockPaymentMethod(Long accountId, Long paymentMethodId);

    boolean isActiveMember(Long accountId, Long participantId);

    boolean activeIncomeExists(Long accountId, Long incomeId);

    /**
     * Opening-balance date of the ACTIVE financial account the payment method resolves to ON {@code date} (link history), locking that account FOR SHARE;
     * empty when the method has no link in force on that date or the account has no opening balance yet.
     */
    Optional<LocalDate> openingDateOfResolvedAccount(Long accountId, Long paymentMethodId, LocalDate date);

    /** Earliest opening-balance date among the ACTIVE opening balances of the account, or empty when none exists. */
    Optional<LocalDate> earliestOpeningDate(Long accountId);

    boolean hasLinkInForce(Long accountId, Long paymentMethodId, LocalDate date);
}
