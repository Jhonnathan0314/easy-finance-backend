package com.easyfinance.cards.application.usecase;

import com.easyfinance.cards.domain.CardRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Small validation helpers shared by the card writers. */
final class CardSupport {

    static final BigDecimal MAX = new BigDecimal("999999999999999");

    private CardSupport() {
    }

    static BigDecimal amount(BigDecimal v, String code, String field, boolean positive) {
        if (v == null || v.stripTrailingZeros().scale() > 2) {
            throw new BusinessRuleViolationException(code, field + " must have at most 2 decimals.");
        }
        BigDecimal r = v.setScale(2, RoundingMode.UNNECESSARY);
        if ((positive ? r.signum() <= 0 : r.signum() < 0) || r.compareTo(MAX) > 0) {
            throw new BusinessRuleViolationException(code, field + " must be " + (positive ? "greater than zero" : "zero or greater") + ".");
        }
        return r;
    }

    static BigDecimal optionalAmount(BigDecimal v, String code, String field) {
        return v == null ? null : amount(v, code, field, false);
    }

    static String text(String v, int max, String code, String field) {
        if (v == null || v.isBlank()) {
            return null;
        }
        if (v.length() > max) {
            throw new BusinessRuleViolationException(code, field + " cannot exceed " + max + " characters.");
        }
        return v.trim();
    }

    static String n(Object v) {
        return v == null ? "" : v instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : v.toString();
    }

    static String hash(String scope, Object... parts) {
        StringBuilder sb = new StringBuilder(scope);
        for (Object p : parts) {
            sb.append('|').append(n(p));
        }
        return CardRules.sha256(sb.toString());
    }
}
