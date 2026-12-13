package com.easyfinance.assets.application.service;

import com.easyfinance.assets.domain.AssetRules;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Shape validation shared by the asset writers (422 stable codes). Nothing is persisted by a rejected request. */
public final class AssetValidation {

    private AssetValidation() {
    }

    public static LocalDate pastOrToday(LocalDate date, LocalDate today, String what) {
        if (date == null) {
            throw new BusinessRuleViolationException("ASSET_DATE_INVALID", what + " is required.");
        }
        if (date.isAfter(today)) {
            throw new BusinessRuleViolationException("ASSET_DATE_INVALID", what + " cannot be after today (" + today + ").");
        }
        return date;
    }

    /** At most 2 decimals; amount > 0 (positive = true) or >= 0. */
    public static BigDecimal money(BigDecimal value, boolean positive, String code, String what) {
        if (value == null || value.stripTrailingZeros().scale() > 2 || (positive ? value.signum() <= 0 : value.signum() < 0) || value.compareTo(AssetRules.MAX_AMOUNT) > 0) {
            throw new BusinessRuleViolationException(code, what + " must be " + (positive ? "greater than zero" : "zero or greater") + " with at most 2 decimals.");
        }
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    /** 0 <= p <= 100 (0 < p when strictlyPositive), at most 3 decimals. */
    public static BigDecimal percent(BigDecimal value, boolean strictlyPositive, String what) {
        if (value == null || value.stripTrailingZeros().scale() > 3 || value.signum() < 0 || value.compareTo(new BigDecimal("100")) > 0 || (strictlyPositive && value.signum() == 0)) {
            throw new BusinessRuleViolationException("OWNERSHIP_PERCENT_INVALID", what + " must be " + (strictlyPositive ? "greater than 0" : "between 0") + " and 100 with at most 3 decimals.");
        }
        return value.setScale(3, java.math.RoundingMode.UNNECESSARY);
    }

    public static String optionalText(String text, int max, String code, String what) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.length() > max) {
            throw new BusinessRuleViolationException(code, what + " cannot exceed " + max + " characters.");
        }
        return text.trim();
    }

    public static String requiredReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new BusinessRuleViolationException("ASSET_REASON_REQUIRED", "reason is required (max 500 characters).");
        }
        return reason.trim();
    }
}
