package com.easyfinance.funds.domain;

import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Validation and normalization of the target of a fund (creation, adjustment and renewal share it). */
public final class FundTargetRules {

    private static final BigDecimal MAX = new BigDecimal("999999999999999");

    private FundTargetRules() {
    }

    public record Target(BigDecimal amount, LocalDate date, DatePrecision precision, BigDecimal expectedAmount, Integer recurrenceMonths) {
    }

    public static BigDecimal money(BigDecimal value, String field) {
        if (value == null) {
            return null;
        }
        if (value.signum() <= 0 || value.compareTo(MAX) > 0 || value.stripTrailingZeros().scale() > 2) {
            throw new BusinessRuleViolationException("FUND_TARGET_INVALID", field + " must be greater than zero with at most 2 decimals.");
        }
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    /**
     * Normalizes a requested target. A date without precision is EXACT; MONTH dates are stored as the first day of the month; NONE carries no date. The date must not be in the
     * past when {@code checkNotPast}. RECURRING requires expectedAmount, recurrenceMonths (1..120) and a target date (the next due date); its target amount IS the expected amount.
     * Other kinds cannot carry expectedAmount / recurrenceMonths.
     */
    public static Target normalize(FundKind kind, BigDecimal amount, LocalDate date, DatePrecision precision, BigDecimal expected, Integer months, LocalDate today, boolean checkNotPast) {
        BigDecimal target = money(amount, "targetAmount");
        BigDecimal exp = money(expected, "expectedAmount");
        DatePrecision p = precision == null ? (date == null ? DatePrecision.NONE : DatePrecision.EXACT) : precision;
        LocalDate d = date;
        if (p == DatePrecision.NONE) {
            if (d != null) {
                throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "targetDate must be empty when targetDatePrecision is NONE.");
            }
        } else {
            if (d == null) {
                throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "targetDate is required with targetDatePrecision " + p + ".");
            }
            if (p == DatePrecision.MONTH) {
                d = d.withDayOfMonth(1);
            }
            LocalDate floor = p == DatePrecision.MONTH ? today.withDayOfMonth(1) : today;
            if (checkNotPast && d.isBefore(floor)) {
                throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "targetDate cannot be in the past.");
            }
        }
        if (kind == FundKind.RECURRING) {
            if (exp == null || months == null || months < 1 || months > 120 || d == null) {
                throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "A RECURRING fund requires expectedAmount, recurrenceMonths (1-120) and the next due date (targetDate).");
            }
            if (target != null && target.compareTo(exp) != 0) {
                throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "In a RECURRING fund the target is the expected amount; do not send a different targetAmount.");
            }
            return new Target(exp, d, p, exp, months);
        }
        if (exp != null || months != null) {
            throw new BusinessRuleViolationException("FUND_TARGET_INVALID", "expectedAmount and recurrenceMonths only apply to RECURRING funds.");
        }
        return new Target(target, d, p, null, null);
    }
}
