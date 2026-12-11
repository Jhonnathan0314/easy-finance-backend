package com.easyfinance.budgets.domain.model;

import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

public final class Budget {

    private static final int MIN_YEAR = 2000;
    private static final int MAX_YEAR = 2100;

    private final Long id;
    private final Long accountId;
    private final Integer year;
    private final Integer month;
    private final String name;
    private final BudgetStatus status;
    private final PeriodType periodType;
    private final LocalDate periodStart;
    private final LocalDate periodEnd;
    private final Instant createdAt;
    private final Instant updatedAt;

    private Budget(Long id, Long accountId, Integer year, Integer month, String name, BudgetStatus status,
                   PeriodType periodType, LocalDate periodStart, LocalDate periodEnd, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.accountId = requireId(accountId, "BUDGET_ACCOUNT_REQUIRED", "Budget account is required.");
        this.year = requireYear(year);
        this.month = requireMonth(month);
        this.name = normalizeName(name);
        this.status = status == null ? BudgetStatus.ACTIVE : status;
        this.periodType = requirePeriodType(periodType);
        this.periodStart = requireDate(periodStart);
        this.periodEnd = requireDate(periodEnd);
        if (periodStart.isAfter(periodEnd)) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget period start must not be after its end.");
        }
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** Calendar-month budget (the historical behaviour): the snapshot is the whole calendar month of (year, month). */
    public static Budget create(Long accountId, Integer year, Integer month, String name) {
        YearMonth label = YearMonth.of(requireYear(year), requireMonth(month));
        return new Budget(null, accountId, year, month, name, BudgetStatus.ACTIVE, PeriodType.CALENDAR_MONTH, label.atDay(1), label.atEndOfMonth(), null, null);
    }

    /** New budget with the resolved snapshot of its period (EF-07). */
    public static Budget create(Long accountId, Integer year, Integer month, String name, PeriodType periodType, LocalDate periodStart, LocalDate periodEnd) {
        return new Budget(null, accountId, year, month, name, BudgetStatus.ACTIVE, periodType, periodStart, periodEnd, null, null);
    }

    public static Budget restore(Long id, Long accountId, Integer year, Integer month, String name, BudgetStatus status, Instant createdAt, Instant updatedAt) {
        YearMonth label = YearMonth.of(requireYear(year), requireMonth(month));
        return new Budget(id, accountId, year, month, name, status, PeriodType.CALENDAR_MONTH, label.atDay(1), label.atEndOfMonth(), createdAt, updatedAt);
    }

    public static Budget restore(Long id, Long accountId, Integer year, Integer month, String name, BudgetStatus status,
                                 PeriodType periodType, LocalDate periodStart, LocalDate periodEnd, Instant createdAt, Instant updatedAt) {
        return new Budget(id, accountId, year, month, name, status, periodType, periodStart, periodEnd, createdAt, updatedAt);
    }

    /** Only name and status change: the period snapshot is immutable. */
    public Budget update(String name, BudgetStatus status) {
        return new Budget(id, accountId, year, month, name, status == null ? this.status : status, periodType, periodStart, periodEnd, createdAt, updatedAt);
    }

    public boolean contains(LocalDate date) {
        return !date.isBefore(periodStart) && !date.isAfter(periodEnd);
    }

    public void ensureActive() {
        if (status != BudgetStatus.ACTIVE) {
            throw new BusinessRuleViolationException("BUDGET_NOT_ACTIVE", "Budget is not active.");
        }
    }

    public Long id() { return id; }
    public Long accountId() { return accountId; }
    public Integer year() { return year; }
    public Integer month() { return month; }
    public String name() { return name; }
    public BudgetStatus status() { return status; }
    public PeriodType periodType() { return periodType; }
    public LocalDate periodStart() { return periodStart; }
    public LocalDate periodEnd() { return periodEnd; }
    public YearMonth label() { return YearMonth.of(year, month); }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }

    static Long requireId(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value;
    }

    static Integer requireYear(Integer value) {
        if (value == null || value < MIN_YEAR || value > MAX_YEAR) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget year is invalid.");
        }
        return value;
    }

    static Integer requireMonth(Integer value) {
        if (value == null || value < 1 || value > 12) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget month is invalid.");
        }
        return value;
    }

    static PeriodType requirePeriodType(PeriodType value) {
        if (value != PeriodType.CALENDAR_MONTH && value != PeriodType.FINANCIAL_CYCLE) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_TYPE_INVALID", "Budget period type must be CALENDAR_MONTH or FINANCIAL_CYCLE.");
        }
        return value;
    }

    static LocalDate requireDate(LocalDate value) {
        if (value == null) {
            throw new BusinessRuleViolationException("BUDGET_PERIOD_INVALID", "Budget period range is required.");
        }
        return value;
    }

    static String normalizeName(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > 150) {
            throw new BusinessRuleViolationException("BUDGET_NAME_INVALID", "Budget name is too long.");
        }
        return trimmed;
    }
}
