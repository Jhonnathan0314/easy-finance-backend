package com.easyfinance.liquidity.domain;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/**
 * Balance of a financial account (R1): opening + movements dated AFTER the opening day up to asOf. The caller sums the signed view amounts by source type; this
 * class only splits and adds them, so it is pure and unit-testable.
 * <p>
 * INVARIANT (EF-09): the balance equals the opening plus the sum of EVERY signed amount the view returns, i.e. the running balance of the ledger. Therefore a
 * source type this class does not know is NEVER ignored silently: it fails explicitly (a new type must be added to the view AND here, in the same change).
 */
public final class BalanceMath {

    /** Source types of v_liquidity_movements. */
    public static final Set<String> LIQUID_SOURCE_TYPES = Set.of("INCOME", "EXPENSE", "DEBT_PAYMENT", "TRANSFER_IN", "TRANSFER_OUT", "CARD_SETTLEMENT",
            "LOAN_DISBURSEMENT", "RECEIVABLE_DISBURSEMENT", "RECEIVABLE_COLLECTION");

    /** The ONE card liability view (EF-11): every consumer of the card liability reads it. v_card_liability_movements (EF-08 / EF-09) is OBSOLETE: it only serves the previous application image. */
    public static final String CARD_LIABILITY_VIEW = "v_card_liability_events_v2";

    /** Value of the additive {@code cardLiabilityBasis} field: every charge of the card counts from its date whatever its payment state (PENDING, PARTIAL, IN_POCKET, PAID). */
    public static final String CARD_LIABILITY_BASIS = "ALL_CARD_CHARGES";

    /** Source types of v_card_liability_events_v2. */
    public static final Set<String> CARD_SOURCE_TYPES = Set.of("EXPENSE_CHARGE", "DEBT_PAYMENT_CHARGE", "CARD_PAYMENT",
            "RECEIVABLE_DISBURSEMENT_CHARGE", "LOAN_DISBURSEMENT_PAYMENT", "RECEIVABLE_COLLECTION_PAYMENT", "CARD_MOVEMENT_CHARGE", "CARD_MOVEMENT_CREDIT");

    /**
     * inflows = incomes, outflows = expenses + debt payments (positive), transfersIn/Out as before; EF-09 adds loanProceeds (loans received), moneyLent (positive
     * outflow) and collections (capital + interest collected).
     */
    public record Breakdown(BigDecimal opening, BigDecimal inflows, BigDecimal outflows, BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal computed,
                            BigDecimal loanProceeds, BigDecimal moneyLent, BigDecimal collections) {
    }

    public record CardBreakdown(BigDecimal opening, BigDecimal charges, BigDecimal payments, BigDecimal computed) {
    }

    private BalanceMath() {
    }

    private static BigDecimal of(Map<String, BigDecimal> totals, String key) {
        return totals.getOrDefault(key, BigDecimal.ZERO);
    }

    private static void requireKnown(Map<String, BigDecimal> totals, Set<String> known, String view) {
        for (String type : totals.keySet()) {
            if (!known.contains(type)) {
                throw new IllegalStateException("Unknown source_type '" + type + "' in " + view + ": BalanceMath must handle every type the view returns, otherwise the balance would not equal the ledger.");
            }
        }
    }

    /**
     * Liquid account: INCOME, LOAN_DISBURSEMENT and RECEIVABLE_COLLECTION (+); EXPENSE, DEBT_PAYMENT and RECEIVABLE_DISBURSEMENT (-, reported as positive outflows);
     * TRANSFER_IN (+), TRANSFER_OUT (-).
     */
    public static Breakdown liquid(BigDecimal opening, Map<String, BigDecimal> signedBySource) {
        requireKnown(signedBySource, LIQUID_SOURCE_TYPES, "v_liquidity_movements");
        BigDecimal inflows = of(signedBySource, "INCOME");
        BigDecimal outflows = of(signedBySource, "EXPENSE").add(of(signedBySource, "DEBT_PAYMENT")).add(of(signedBySource, "CARD_SETTLEMENT")).negate();
        BigDecimal in = of(signedBySource, "TRANSFER_IN");
        BigDecimal out = of(signedBySource, "TRANSFER_OUT").negate();
        BigDecimal loans = of(signedBySource, "LOAN_DISBURSEMENT");
        BigDecimal lent = of(signedBySource, "RECEIVABLE_DISBURSEMENT").negate();
        BigDecimal collected = of(signedBySource, "RECEIVABLE_COLLECTION");
        BigDecimal computed = opening.add(inflows).subtract(outflows).add(in).subtract(out).add(loans).subtract(lent).add(collected);
        return new Breakdown(opening, inflows, outflows, in, out, computed, loans, lent, collected);
    }

    /**
     * Credit card: debt = opening + charges - payments. charges = expenses of the card (any payment state), debt payments / money lent charged to it and card charges (interest, fees...);
     * payments = LIABILITY_PAYMENTs, loans / collections paid into it and card credits (refunds, reversals). Installment purchases never appear: their debt is the liability.
     */
    public static CardBreakdown card(BigDecimal opening, Map<String, BigDecimal> signedBySource) {
        requireKnown(signedBySource, CARD_SOURCE_TYPES, CARD_LIABILITY_VIEW);
        BigDecimal charges = of(signedBySource, "EXPENSE_CHARGE").add(of(signedBySource, "DEBT_PAYMENT_CHARGE")).add(of(signedBySource, "RECEIVABLE_DISBURSEMENT_CHARGE")).add(of(signedBySource, "CARD_MOVEMENT_CHARGE"));
        BigDecimal payments = of(signedBySource, "CARD_PAYMENT").add(of(signedBySource, "LOAN_DISBURSEMENT_PAYMENT")).add(of(signedBySource, "RECEIVABLE_COLLECTION_PAYMENT")).add(of(signedBySource, "CARD_MOVEMENT_CREDIT")).negate();
        return new CardBreakdown(opening, charges, payments, opening.add(charges).subtract(payments));
    }
}
