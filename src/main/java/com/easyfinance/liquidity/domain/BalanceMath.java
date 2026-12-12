package com.easyfinance.liquidity.domain;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Balance of a financial account (R1): opening + movements dated AFTER the opening day up to asOf. The caller sums the signed view amounts by
 * source type; this class only splits and adds them, so it is pure and unit-testable.
 */
public final class BalanceMath {

    public record Breakdown(BigDecimal opening, BigDecimal inflows, BigDecimal outflows, BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal computed) {
    }

    public record CardBreakdown(BigDecimal opening, BigDecimal charges, BigDecimal payments, BigDecimal computed) {
    }

    private BalanceMath() {
    }

    private static BigDecimal of(Map<String, BigDecimal> totals, String key) {
        return totals.getOrDefault(key, BigDecimal.ZERO);
    }

    /** Liquid account: INCOME (+), EXPENSE and DEBT_PAYMENT (-, reported as positive outflows), TRANSFER_IN (+), TRANSFER_OUT (-). */
    public static Breakdown liquid(BigDecimal opening, Map<String, BigDecimal> signedBySource) {
        BigDecimal inflows = of(signedBySource, "INCOME");
        BigDecimal outflows = of(signedBySource, "EXPENSE").add(of(signedBySource, "DEBT_PAYMENT")).negate();
        BigDecimal in = of(signedBySource, "TRANSFER_IN");
        BigDecimal out = of(signedBySource, "TRANSFER_OUT").negate();
        BigDecimal computed = opening.add(inflows).subtract(outflows).add(in).subtract(out);
        return new Breakdown(opening, inflows, outflows, in, out, computed);
    }

    /** Credit card: debt = opening + charges - payments. */
    public static CardBreakdown card(BigDecimal opening, Map<String, BigDecimal> signedBySource) {
        BigDecimal charges = of(signedBySource, "EXPENSE_CHARGE").add(of(signedBySource, "DEBT_PAYMENT_CHARGE"));
        BigDecimal payments = of(signedBySource, "CARD_PAYMENT").negate();
        return new CardBreakdown(opening, charges, payments, opening.add(charges).subtract(payments));
    }
}
