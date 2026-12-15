package com.easyfinance.income.domain.model;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

public final class Income {

    private final Long id;
    private final Long accountId;
    private final Long categoryId;
    private final Long participantId;
    private final String description;
    private final Money amount;
    private final LocalDate incomeDate;
    private final IncomeStatus status;
    private final Long financialAccountId;
    /** CICLOS-01 F1: explicit financial period (closing month label). {@code null} = automatic by date; the received date is never altered. */
    private final YearMonth assignedPeriod;
    private final Instant createdAt;
    private final Instant updatedAt;

    private Income(Long id, Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate, IncomeStatus status, Long financialAccountId, YearMonth assignedPeriod, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.accountId = requireId(accountId, "INCOME_ACCOUNT_REQUIRED", "Account id is required.");
        this.categoryId = requireId(categoryId, "INCOME_CATEGORY_REQUIRED", "Income category is required.");
        this.participantId = requireId(participantId, "INCOME_PARTICIPANT_REQUIRED", "Participant id is required.");
        this.description = IncomeText.normalizeDescription(description);
        this.amount = requirePositiveAmount(amount);
        this.incomeDate = requireIncomeDate(incomeDate);
        this.status = requireStatus(status);
        this.financialAccountId = financialAccountId;
        this.assignedPeriod = requirePeriod(assignedPeriod);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static Income create(Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate) {
        return new Income(null, accountId, categoryId, participantId, description, amount, incomeDate, IncomeStatus.ACTIVE, null, null, null, null);
    }

    public static Income create(Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate, Long financialAccountId) {
        return new Income(null, accountId, categoryId, participantId, description, amount, incomeDate, IncomeStatus.ACTIVE, financialAccountId, null, null, null);
    }

    public static Income create(Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate, Long financialAccountId, YearMonth assignedPeriod) {
        return new Income(null, accountId, categoryId, participantId, description, amount, incomeDate, IncomeStatus.ACTIVE, financialAccountId, assignedPeriod, null, null);
    }

    public static Income restore(Long id, Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate, IncomeStatus status, Instant createdAt, Instant updatedAt) {
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, status, null, null, createdAt, updatedAt);
    }

    public static Income restore(Long id, Long accountId, Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate, IncomeStatus status, Long financialAccountId, YearMonth assignedPeriod, Instant createdAt, Instant updatedAt) {
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, status, financialAccountId, assignedPeriod, createdAt, updatedAt);
    }

    public Income update(Long categoryId, Long participantId, String description, Money amount, LocalDate incomeDate) {
        ensureActive();
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, status, financialAccountId, assignedPeriod, createdAt, updatedAt);
    }

    /** CICLOS-01 F1: same income with another explicit financial period ({@code null} = automatic). Date, amount and every other fact stay untouched. */
    public Income withAssignedPeriod(YearMonth period) {
        ensureActive();
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, status, financialAccountId, period, createdAt, updatedAt);
    }

    /** Same income with another destination financial account (EF-08). */
    public Income withFinancialAccount(Long newFinancialAccountId) {
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, status, newFinancialAccountId, assignedPeriod, createdAt, updatedAt);
    }

    public Income cancel() {
        ensureActive();
        return new Income(id, accountId, categoryId, participantId, description, amount, incomeDate, IncomeStatus.CANCELLED, financialAccountId, assignedPeriod, createdAt, updatedAt);
    }

    public void ensureActive() {
        if (status == IncomeStatus.CANCELLED) {
            throw new BusinessRuleViolationException("INCOME_ALREADY_CANCELLED", "Income is already cancelled.");
        }
        if (status != IncomeStatus.ACTIVE) {
            throw new BusinessRuleViolationException("INCOME_NOT_ACTIVE", "Income is not active.");
        }
    }

    public Long id() { return id; }
    public Long accountId() { return accountId; }
    public Long categoryId() { return categoryId; }
    public Long participantId() { return participantId; }
    public String description() { return description; }
    public Money amount() { return amount; }
    public LocalDate incomeDate() { return incomeDate; }
    public IncomeStatus status() { return status; }
    public Long financialAccountId() { return financialAccountId; }
    public YearMonth assignedPeriod() { return assignedPeriod; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }

    private static Long requireId(Long value, String code, String message) {
        if (value == null) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value;
    }

    private static Money requirePositiveAmount(Money value) {
        if (value == null || value.amount() == null || value.amount().compareTo(BigDecimal.ZERO) <= 0 || value.currency() != CurrencyCode.COP) {
            throw new BusinessRuleViolationException("INCOME_AMOUNT_INVALID", "Income amount must be greater than zero in COP.");
        }
        return value;
    }

    private static LocalDate requireIncomeDate(LocalDate value) {
        if (value == null) {
            throw new BusinessRuleViolationException("INCOME_DATE_INVALID", "Income date is required.");
        }
        return value;
    }

    private static YearMonth requirePeriod(YearMonth value) {
        if (value != null && (value.getYear() < 2000 || value.getYear() > 2100)) {
            throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "Income financial period is invalid.");
        }
        return value;
    }

    private static IncomeStatus requireStatus(IncomeStatus value) {
        if (value == null) {
            throw new BusinessRuleViolationException("INCOME_STATUS_REQUIRED", "Income status is required.");
        }
        return value;
    }
}
