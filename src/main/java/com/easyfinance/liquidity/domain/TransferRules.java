package com.easyfinance.liquidity.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

/** Derivation and basic rules of a transfer between financial accounts (R3, D5). The kind is NEVER chosen by the caller. */
public final class TransferRules {

    public enum TransferKind {
        /** liquid -> liquid: total liquidity unchanged. */
        ASSET_TRANSFER,
        /** liquid -> credit card: total liquidity and card liability both go down by the amount. */
        LIABILITY_PAYMENT
    }

    public static final String CASH_WITHDRAWAL = "CASH_WITHDRAWAL";

    public record Derived(TransferKind kind, String subtype) {
    }

    private TransferRules() {
    }

    public static Derived derive(FinancialAccountKind from, FinancialAccountKind to) {
        if (!from.isLiquid()) {
            throw new BusinessRuleViolationException("TRANSFER_SOURCE_NOT_LIQUID", "The source of a transfer must be a cash, bank or wallet account (money cannot leave a credit card).");
        }
        if (to == FinancialAccountKind.CREDIT_CARD) {
            return new Derived(TransferKind.LIABILITY_PAYMENT, null);
        }
        return new Derived(TransferKind.ASSET_TRANSFER, to == FinancialAccountKind.CASH ? CASH_WITHDRAWAL : null);
    }
}
