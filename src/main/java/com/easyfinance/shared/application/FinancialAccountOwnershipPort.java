package com.easyfinance.shared.application;

import java.time.LocalDate;

/**
 * EF-08 rule extended by EF-09 to debts and receivables: a MEMBER (not ACCOUNT_ADMIN/OWNER) can only create, modify or cancel money movements that land in a
 * financial account it owns. Implemented by the liquidity module.
 */
public interface FinancialAccountOwnershipPort {

    /**
     * Resolves the financial account the payment method points to ON {@code date} (link history, same resolution as the liquidity views) and, when it is not owned by
     * {@code memberParticipantId}, throws a 403 {@link com.easyfinance.shared.domain.ForbiddenOperationException} with {@code errorCode}. Does nothing when
     * {@code memberParticipantId} is null (administrators), when the method or date is null, or when the method has no link in force (the movement stays unassigned).
     * Locks the resolved financial account FOR SHARE; call it inside the write transaction, after the account/debt/payment-method locks.
     */
    void requireOwnedByMember(Long accountId, Long paymentMethodId, LocalDate date, Long memberParticipantId, String errorCode);
}
