package com.easyfinance.receivables.application.service;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Monetary validation of the module: at most two decimals (never rounded silently) and a bounded range. */
public final class Amounts {

    static final BigDecimal MAX = new BigDecimal("999999999999.99");

    private Amounts() {
    }

    /** Null stays null. Negative, more than two decimals or above the range are rejected. */
    public static BigDecimal money(BigDecimal value, String field) {
        if (value == null) {
            return null;
        }
        if (value.signum() < 0) {
            throw new BusinessRuleViolationException("AMOUNT_NEGATIVE", field + " cannot be negative.");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            throw new BusinessRuleViolationException("AMOUNT_SCALE_INVALID", field + " accepts at most two decimals.");
        }
        BigDecimal scaled = value.setScale(2, RoundingMode.UNNECESSARY);
        if (scaled.compareTo(MAX) > 0) {
            throw new BusinessRuleViolationException("AMOUNT_OUT_OF_RANGE", field + " is out of range.");
        }
        return scaled;
    }

    public static BigDecimal positiveMoney(BigDecimal value, String field, String code) {
        BigDecimal scaled = money(value, field);
        if (scaled == null || scaled.signum() <= 0) {
            throw new BusinessRuleViolationException(code, field + " must be greater than zero.");
        }
        return scaled;
    }
}
