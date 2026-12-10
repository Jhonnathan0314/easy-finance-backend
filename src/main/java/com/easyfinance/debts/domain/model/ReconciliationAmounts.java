package com.easyfinance.debts.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Monetary semantics of a reconciliation (EF-03). All values are derived from the expense amount (E), the debt
 * payment amount (P) and the explicit treatment; nothing is stored. Every field is non-negative so amounts of
 * opposite sign are never netted when aggregated.
 *
 * <ul>
 *   <li>{@code coveredAmount} = min(E, P)</li>
 *   <li>{@code cashOutflowAmount} = P + excess (what the reconciled operation counts in cash)</li>
 *   <li>{@code excessCashAmount} = (E - P) when E &gt; P and the treatment is PAYMENT_PLUS_EXCESS, else 0</li>
 *   <li>{@code recordDifferenceAmount} = (E - P) when E &gt; P and the treatment is PAYMENT_ONLY, else 0</li>
 *   <li>{@code paymentAboveExpenseAmount} = (P - E) when P &gt; E, else 0</li>
 *   <li>{@code cashDuplicateRemovedAmount} = E - excess (the expense amount that no longer counts as a separate cash outflow)</li>
 * </ul>
 */
public record ReconciliationAmounts(
        BigDecimal expenseAmount,
        BigDecimal paymentAmount,
        BigDecimal amountDifference,
        BigDecimal coveredAmount,
        BigDecimal cashOutflowAmount,
        BigDecimal excessCashAmount,
        BigDecimal recordDifferenceAmount,
        BigDecimal paymentAboveExpenseAmount,
        BigDecimal cashDuplicateRemovedAmount
) {

    /** Treatment required/allowed by the sign of (E - P). */
    public static boolean treatmentRequired(BigDecimal expenseAmount, BigDecimal paymentAmount) {
        return expenseAmount.compareTo(paymentAmount) != 0;
    }

    public static boolean isAllowed(BigDecimal expenseAmount, BigDecimal paymentAmount, ReconciliationDifferenceTreatment treatment) {
        if (treatment == null) {
            return false;
        }
        if (treatment == ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS) {
            return expenseAmount.compareTo(paymentAmount) > 0;
        }
        return true;
    }

    public static ReconciliationAmounts of(BigDecimal expenseAmount, BigDecimal paymentAmount, ReconciliationDifferenceTreatment treatment) {
        BigDecimal e = scale(expenseAmount);
        BigDecimal p = scale(paymentAmount);
        ReconciliationDifferenceTreatment effective = treatment == null ? ReconciliationDifferenceTreatment.PAYMENT_ONLY : treatment;
        if (!isAllowed(e, p, effective)) {
            throw new IllegalArgumentException("Treatment " + effective + " is not allowed for the given amounts.");
        }
        BigDecimal difference = e.subtract(p);
        boolean expenseGreater = difference.signum() > 0;
        BigDecimal excess = expenseGreater && effective == ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS ? difference : zero();
        BigDecimal recordDifference = expenseGreater && effective == ReconciliationDifferenceTreatment.PAYMENT_ONLY ? difference : zero();
        BigDecimal paymentAbove = difference.signum() < 0 ? difference.negate() : zero();
        return new ReconciliationAmounts(
                e,
                p,
                difference,
                e.min(p),
                p.add(excess),
                excess,
                recordDifference,
                paymentAbove,
                e.subtract(excess)
        );
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2);
    }
}
