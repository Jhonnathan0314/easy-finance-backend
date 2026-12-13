package com.easyfinance.cards.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Classification and validation rules of the card movements, statements and opening composition (EF-11 rules E, F, B). Pure. */
public final class CardRules {

    public static final Set<String> CHARGE_KINDS = Set.of("INTEREST", "LATE_INTEREST", "FEE", "INSURANCE", "TAX", "OTHER_CHARGE");
    public static final Set<String> CREDIT_KINDS = Set.of("REFUND", "CHARGE_REVERSAL", "OTHER_CREDIT");
    public static final Set<String> FINANCIAL_KINDS = Set.of("INTEREST", "LATE_INTEREST", "FEE");
    public static final Set<String> RECONCILIATION_CAUSES = Set.of("UNRECORDED_PURCHASE", "PAYMENT_NOT_REGISTERED", "INTEREST_FEE_NOT_REGISTERED", "INSTALLMENT_TIMING", "BANK_ERROR", "ROUNDING", "OTHER");
    public static final Set<String> COMPONENTS = Set.of("PREVIOUS_BALANCE", "PURCHASES", "INSTALLMENTS", "INTEREST", "FEES", "OTHER_CHARGES", "CREDITS", "PAYMENTS", "STATEMENT_TOTAL");

    public enum EconomicClass { FINANCIAL_COST, CONSUMPTION, NEGATIVE_CONSUMPTION, NEGATIVE_FINANCIAL_COST, LIABILITY_ONLY }

    private CardRules() {
    }

    public static String direction(String kind) {
        if (CHARGE_KINDS.contains(kind)) {
            return "CHARGE";
        }
        if (CREDIT_KINDS.contains(kind)) {
            return "CREDIT";
        }
        throw new BusinessRuleViolationException("CARD_MOVEMENT_INVALID", "kind must be one of " + new java.util.TreeSet<>(union()) + ".");
    }

    private static Set<String> union() {
        java.util.Set<String> all = new java.util.HashSet<>(CHARGE_KINDS);
        all.addAll(CREDIT_KINDS);
        return all;
    }

    /**
     * Rule E: INTEREST, LATE_INTEREST (mora) and FEE (cuota de manejo) = financial cost; INSURANCE, TAX (also the VAT on fees) = non financial consumption; OTHER_CHARGE = non financial consumption with a
     * pending classification warning; REFUND = negative consumption of the expense of origin, on the date of the refund; CHARGE_REVERSAL reverses the component of the (mandatory) reversed kind;
     * OTHER_CREDIT = liability only, unclassified.
     */
    public static EconomicClass classify(String kind, String reversedKind) {
        return switch (kind) {
            case "INTEREST", "LATE_INTEREST", "FEE" -> EconomicClass.FINANCIAL_COST;
            case "INSURANCE", "TAX", "OTHER_CHARGE" -> EconomicClass.CONSUMPTION;
            case "REFUND" -> EconomicClass.NEGATIVE_CONSUMPTION;
            case "CHARGE_REVERSAL" -> FINANCIAL_KINDS.contains(reversedKind) ? EconomicClass.NEGATIVE_FINANCIAL_COST : EconomicClass.NEGATIVE_CONSUMPTION;
            default -> EconomicClass.LIABILITY_ONLY;
        };
    }

    /** True when the kind adds a classification warning (the user has not said what the charge is). */
    public static boolean classificationPending(String kind) {
        return "OTHER_CHARGE".equals(kind) || "OTHER_CREDIT".equals(kind);
    }

    /** Component of a statement a movement kind belongs to (used when comparing the declared statement with the calculated one). */
    public static String component(String kind, String reversedKind) {
        String k = "CHARGE_REVERSAL".equals(kind) ? reversedKind : kind;
        return switch (k) {
            case "INTEREST", "LATE_INTEREST" -> "INTEREST";
            case "FEE", "INSURANCE" -> "FEES";
            case "TAX", "OTHER_CHARGE" -> "OTHER_CHARGES";
            default -> "CREDITS";
        };
    }

    /** Accumulated guard of the references (a card charge classified or refunded in total never exceeds the effective amount of the expense). */
    public static boolean fits(BigDecimal effective, BigDecimal referenced, BigDecimal adding) {
        return referenced.add(adding).compareTo(effective) <= 0;
    }

    /** Coherence of the components of a statement (warning only, the bank commands): total = previous + purchases + installments + interest + fees + other - credits - payments. */
    public static BigDecimal componentsDifference(BigDecimal previous, BigDecimal purchases, BigDecimal installments, BigDecimal interest, BigDecimal fees, BigDecimal other, BigDecimal credits,
                                                  BigDecimal payments, BigDecimal total) {
        if (previous == null && purchases == null && installments == null && interest == null && fees == null && other == null && credits == null && payments == null) {
            return null;
        }
        BigDecimal expected = z(previous).add(z(purchases)).add(z(installments)).add(z(interest)).add(z(fees)).add(z(other)).subtract(z(credits)).subtract(z(payments));
        return total.subtract(expected);
    }

    private static BigDecimal z(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** installment_capital hash frozen with the composition: ids and principals, order independent. */
    public static String installmentHash(Map<Long, BigDecimal> principalByDebt) {
        StringBuilder sb = new StringBuilder("installments");
        principalByDebt.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> sb.append('|').append(e.getKey()).append(':').append(e.getValue().stripTrailingZeros().toPlainString()));
        return sha256(sb.toString());
    }

    public static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static List<String> openingStatus(BigDecimal revolvingBalance, BigDecimal openingAmount, boolean compositionExists, boolean openingExists) {
        if (!openingExists) {
            return List.of();
        }
        if (!compositionExists) {
            return List.of("CARD_OPENING_COMPOSITION_MISSING");
        }
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (revolvingBalance.signum() < 0) {
            out.add("INSTALLMENT_CAPITAL_EXCEEDS_DECLARED_TOTAL");
        }
        if (revolvingBalance.compareTo(openingAmount) != 0) {
            out.add("CARD_OPENING_MISMATCH");
        }
        return out;
    }
}
