package com.easyfinance.expenses.domain.model;

import java.math.BigDecimal;

/**
 * EF-04: single source of truth (Java side) for the derived financial state of an installment purchase.
 * The SQL filter of the expense listing mirrors these rules; the equivalence is verified by integration tests.
 *
 * <p>Precedence: REQUIRES_REVIEW, NO_ACTIVE_OBLIGATION, SETTLED, PARTIALLY_PAID, PENDING.
 *
 * <p>Invariants of the real domain: the debt of an installment purchase is created with totalAmount = purchase amount
 * and remainingBalance = totalAmount; only the capital of ACTIVE payments reduces the balance (interest never does);
 * scheduledTotalAmount (installment x count, includes interest) is NOT part of these checks.
 *
 * <p>Ambiguous cases: a CANCELLED debt with a still ACTIVE purchase is NO_ACTIVE_OBLIGATION (the obligation no longer
 * exists), and a CANCELLED debt with amortized capital is NO_ACTIVE_OBLIGATION as long as the figures are internally
 * consistent; a cancelled debt is never SETTLED.
 */
public final class InstallmentFinancialStateClassifier {

    private InstallmentFinancialStateClassifier() {
    }

    public static InstallmentFinancialAssessment classify(ExpenseStatus expenseStatus, BigDecimal expenseAmount, InstallmentDebtFacts debt) {
        if (debt == null) {
            return new InstallmentFinancialAssessment(InstallmentFinancialState.REQUIRES_REVIEW, null, false);
        }
        if (isInconsistent(expenseStatus, expenseAmount, debt)) {
            return new InstallmentFinancialAssessment(InstallmentFinancialState.REQUIRES_REVIEW, debt, false);
        }
        if (debt.debtState() == InstallmentDebtState.CANCELLED) {
            return new InstallmentFinancialAssessment(InstallmentFinancialState.NO_ACTIVE_OBLIGATION, debt, true);
        }
        if (debt.debtState() == InstallmentDebtState.PAID) {
            return new InstallmentFinancialAssessment(InstallmentFinancialState.SETTLED, debt, true);
        }
        InstallmentFinancialState state = debt.amortizedCapital().signum() > 0
                ? InstallmentFinancialState.PARTIALLY_PAID
                : InstallmentFinancialState.PENDING;
        return new InstallmentFinancialAssessment(state, debt, true);
    }

    static boolean isInconsistent(ExpenseStatus expenseStatus, BigDecimal expenseAmount, InstallmentDebtFacts debt) {
        BigDecimal original = debt.originalCapital();
        BigDecimal amortized = debt.amortizedCapital();
        BigDecimal remaining = debt.storedRemaining();
        return original.compareTo(expenseAmount) != 0
                || amortized.signum() < 0
                || amortized.compareTo(original) > 0
                || remaining.signum() < 0
                || remaining.compareTo(original.subtract(amortized)) != 0
                || debt.interestPaid().signum() < 0
                || (debt.debtState() == InstallmentDebtState.PAID && remaining.signum() > 0)
                || (debt.debtState() == InstallmentDebtState.ACTIVE && amortized.compareTo(original) == 0)
                || (expenseStatus == ExpenseStatus.CANCELLED && debt.debtState() != InstallmentDebtState.CANCELLED);
    }
}
