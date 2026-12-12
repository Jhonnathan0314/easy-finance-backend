package com.easyfinance.liquidity.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/** Data-quality heuristic: a SIMPLE expense that looks like a cash withdrawal registered as spending (it should be a CASH_WITHDRAWAL transfer instead). Informative only. */
public final class WithdrawalHeuristic {

    private static final Pattern WORDS = Pattern.compile("(?iu)\\b(retiro|retir[eé]|cajero|atm|withdraw(al)?|avance\\s+(en\\s+)?efectivo)\\b");

    private WithdrawalHeuristic() {
    }

    public static boolean looksLikeWithdrawal(String description, String paymentMethodType) {
        if (description == null || paymentMethodType == null) {
            return false;
        }
        boolean fromBankInstrument = java.util.Set.of("DEBIT_CARD", "BANK_ACCOUNT", "DIGITAL_WALLET").contains(paymentMethodType.toUpperCase(Locale.ROOT));
        return fromBankInstrument && WORDS.matcher(description).find();
    }
}
