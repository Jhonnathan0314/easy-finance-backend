package com.easyfinance.liquidity.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.LocalDate;

/** Rules of the payment method -> financial account link history. */
public final class LinkRules {

    private LinkRules() {
    }

    /** CASH <-> CASH; DEBIT/BANK/WALLET <-> BANK or WALLET; CREDIT <-> CREDIT_CARD; OTHER <-> any LIQUID account. */
    public static boolean compatible(String paymentMethodType, FinancialAccountKind kind) {
        return switch (paymentMethodType) {
            case "CASH" -> kind == FinancialAccountKind.CASH;
            case "DEBIT_CARD", "BANK_ACCOUNT", "DIGITAL_WALLET" -> kind == FinancialAccountKind.BANK_ACCOUNT || kind == FinancialAccountKind.DIGITAL_WALLET;
            case "CREDIT_CARD" -> kind == FinancialAccountKind.CREDIT_CARD;
            case "OTHER" -> kind.isLiquid();
            default -> false;
        };
    }

    public static void requireCompatible(String paymentMethodType, FinancialAccountKind kind) {
        if (!compatible(paymentMethodType, kind)) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_KIND_MISMATCH",
                    "A " + paymentMethodType + " payment method cannot be linked to a " + kind + " financial account.");
        }
    }

    /** What to do with a link request for a payment method that may already have an open link. */
    public enum Action { NO_CHANGE, CREATE_FIRST, RELINK }

    /**
     * @param currentAccountId financial account of the open link (null = none)
     * @param currentFrom      effective_from of the open link
     * @param explicitFrom     effectiveFrom sent by the caller (null = default today)
     */
    public static Action plan(Long currentAccountId, LocalDate currentFrom, Long targetAccountId, LocalDate explicitFrom, LocalDate effectiveFrom) {
        if (currentAccountId != null && currentAccountId.equals(targetAccountId) && explicitFrom == null) {
            return Action.NO_CHANGE;
        }
        if (currentAccountId == null) {
            return Action.CREATE_FIRST;
        }
        if (currentAccountId.equals(targetAccountId) && effectiveFrom.equals(currentFrom)) {
            return Action.NO_CHANGE;
        }
        if (!effectiveFrom.isAfter(currentFrom)) {
            throw new BusinessRuleViolationException("LINK_EFFECTIVE_FROM_NOT_AFTER_CURRENT",
                    "The new link must start after the current one (" + currentFrom + "); past attributions are never rewritten.");
        }
        return Action.RELINK;
    }

    /** The closing date of the previous link when a new one starts on {@code newFrom}. */
    public static LocalDate closeDate(LocalDate newFrom) {
        return newFrom.minusDays(1);
    }
}
