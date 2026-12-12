package com.easyfinance.income.application.port.out;

import java.time.LocalDate;

/** EF-08: validates the financial account that receives an income (ACTIVE, liquid, income dated after its opening day). Implemented by the liquidity module. */
public interface IncomeDestinationPort {

    /** Must run inside the income write transaction. Throws a 404/422 domain exception when the destination is not acceptable. */
    default void validate(Long accountId, Long financialAccountId, LocalDate incomeDate) {
        validate(accountId, financialAccountId, incomeDate, null);
    }

    /** When {@code requiredOwnerParticipantId} is not null (the caller is a MEMBER) the destination must be owned by that participant, else 403 INCOME_DESTINATION_NOT_ALLOWED. */
    void validate(Long accountId, Long financialAccountId, LocalDate incomeDate, Long requiredOwnerParticipantId);
}
