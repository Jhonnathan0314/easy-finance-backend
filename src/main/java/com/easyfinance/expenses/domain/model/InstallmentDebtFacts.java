package com.easyfinance.expenses.domain.model;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Raw facts read from the debt of an installment purchase.
 *
 * @param originalCapital debt.totalAmount (capital financed = purchase amount; never includes interest nor scheduled total)
 * @param storedRemaining debt.remainingBalance as persisted
 * @param amortizedCapital sum of capital of ACTIVE payments only
 * @param interestPaid sum of interest of ACTIVE payments only (never amortizes capital)
 */
public record InstallmentDebtFacts(
        Long debtId,
        InstallmentDebtState debtState,
        BigDecimal originalCapital,
        BigDecimal storedRemaining,
        BigDecimal amortizedCapital,
        BigDecimal interestPaid
) {
    public InstallmentDebtFacts {
        Objects.requireNonNull(debtId, "debtId");
        Objects.requireNonNull(debtState, "debtState");
        Objects.requireNonNull(originalCapital, "originalCapital");
        Objects.requireNonNull(storedRemaining, "storedRemaining");
        amortizedCapital = amortizedCapital == null ? BigDecimal.ZERO : amortizedCapital;
        interestPaid = interestPaid == null ? BigDecimal.ZERO : interestPaid;
    }
}
