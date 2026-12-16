package com.easyfinance.debts.domain.model;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public final class Debt {

    private final Long id;
    private final Long accountId;
    private final Long participantId;
    private final Long originExpenseId;
    private final DebtSourceType sourceType;
    private final String name;
    private final String description;
    private final Money totalAmount;
    private final Money scheduledTotalAmount;
    private final Money remainingBalance;
    private final Integer installmentCount;
    private final Money installmentAmount;
    private final LocalDate startDate;
    private final LocalDate endDate;
    private final DebtState state;
    private final String notes;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final DebtRepaymentMode repaymentMode;
    private final BigDecimal periodicInterestRate;
    private final DebtInterestPeriod interestPeriod;
    private final LocalDate originatedOn;
    private final boolean includeInBudget;
    private final Long budgetCategoryId;

    private Debt(
            Long id,
            Long accountId,
            Long participantId,
            Long originExpenseId,
            DebtSourceType sourceType,
            String name,
            String description,
            Money totalAmount,
            Money scheduledTotalAmount,
            Money remainingBalance,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate endDate,
            DebtState state,
            String notes,
            Instant createdAt,
            Instant updatedAt,
            DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod,
            LocalDate originatedOn,
            boolean includeInBudget
    ) {
        this(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount,
                remainingBalance, installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt,
                repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, null);
    }

    private Debt(
            Long id, Long accountId, Long participantId, Long originExpenseId, DebtSourceType sourceType, String name,
            String description, Money totalAmount, Money scheduledTotalAmount, Money remainingBalance, Integer installmentCount,
            Money installmentAmount, LocalDate startDate, LocalDate endDate, DebtState state, String notes, Instant createdAt,
            Instant updatedAt, DebtRepaymentMode repaymentMode, BigDecimal periodicInterestRate, DebtInterestPeriod interestPeriod,
            LocalDate originatedOn, boolean includeInBudget, Long budgetCategoryId
    ) {
        this.id = id;
        this.accountId = requireId(accountId, "DEBT_ACCOUNT_REQUIRED", "Account id is required.");
        this.participantId = requireId(participantId, "DEBT_PARTICIPANT_REQUIRED", "Participant id is required.");
        this.originExpenseId = originExpenseId;
        this.sourceType = requireSource(sourceType);
        this.name = DebtText.normalizeName(name);
        this.description = DebtText.normalizeDescription(description);
        this.totalAmount = requirePositiveAmount(totalAmount, "DEBT_AMOUNT_INVALID", "Debt total amount must be greater than zero in COP.");
        this.scheduledTotalAmount = requireScheduledTotalAmount(scheduledTotalAmount, this.totalAmount);
        this.remainingBalance = requireRemainingBalance(remainingBalance, this.totalAmount);
        this.repaymentMode = repaymentMode == null ? DebtRepaymentMode.STANDARD : repaymentMode;
        this.installmentCount = validateInstallmentCount(installmentCount, sourceType);
        this.installmentAmount = validateInstallmentAmount(installmentAmount, sourceType);
        this.startDate = requireStartDate(startDate);
        this.endDate = endDate;
        this.state = requireState(state);
        this.notes = DebtText.normalizeNotes(notes);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.originatedOn = originatedOn;
        this.includeInBudget = includeInBudget;
        this.budgetCategoryId = budgetCategoryId;
        this.periodicInterestRate = normalizeRate(periodicInterestRate, this.repaymentMode);
        this.interestPeriod = resolveInterestPeriod(interestPeriod, this.repaymentMode);
        validateSourceConsistency();
        validateInterestOnlyConsistency();
    }

    private Debt(
            Long id, Long accountId, Long participantId, Long originExpenseId, DebtSourceType sourceType,
            String name, String description, Money totalAmount, Money scheduledTotalAmount, Money remainingBalance,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate endDate,
            DebtState state, String notes, Instant createdAt, Instant updatedAt, DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate, DebtInterestPeriod interestPeriod, LocalDate originatedOn
    ) {
        this(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount,
                scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate,
                state, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod,
                originatedOn, false);
    }

    public static Debt createManual(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes
    ) {
        return createManual(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes, null);
    }

    public static Debt createManual(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes,
            Money initialRemainingBalance
    ) {
        return createManual(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes, initialRemainingBalance, null, null, null);
    }

    /** Scheduled manual debt carrying the (optional) new fields: a rate or period is rejected, only originatedOn is kept. */
    public static Debt createManual(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes,
            Money initialRemainingBalance,
            BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod,
            LocalDate originatedOn
    ) {
        if (interestPeriod != null) {
            throw new BusinessRuleViolationException("DEBT_INTEREST_RATE_INVALID", "An interest period is only allowed for interest-only debts.");
        }
        LocalDate endDate = installmentCount == null ? dueDate : calculateEndDate(startDate, installmentCount);
        Money scheduledTotal = scheduledTotalAmount(totalAmount, installmentCount, installmentAmount);
        return createManual(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes, initialRemainingBalance, periodicInterestRate, interestPeriod, originatedOn, false);
    }

    public static Debt createManual(
            Long accountId, Long participantId, String name, String description, Money totalAmount,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate dueDate,
            String notes, Money initialRemainingBalance, BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod, LocalDate originatedOn, boolean includeInBudget
    ) {
        if (interestPeriod != null) {
            throw new BusinessRuleViolationException("DEBT_INTEREST_RATE_INVALID", "An interest period is only allowed for interest-only debts.");
        }
        LocalDate endDate = installmentCount == null ? dueDate : calculateEndDate(startDate, installmentCount);
        Money scheduledTotal = scheduledTotalAmount(totalAmount, installmentCount, installmentAmount);
        return new Debt(null, accountId, participantId, null, DebtSourceType.MANUAL, name, description, totalAmount, scheduledTotal, initialRemainingBalance, installmentCount, installmentAmount, startDate, endDate, DebtState.ACTIVE, notes, null, null, DebtRepaymentMode.STANDARD, periodicInterestRate, null, originatedOn, includeInBudget);
    }

    public static Debt createManual(
            Long accountId, Long participantId, String name, String description, Money totalAmount,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate dueDate,
            String notes, Money initialRemainingBalance, BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod, LocalDate originatedOn, boolean includeInBudget, Long budgetCategoryId
    ) {
        Debt base = createManual(accountId, participantId, name, description, totalAmount, installmentCount, installmentAmount,
                startDate, dueDate, notes, initialRemainingBalance, periodicInterestRate, interestPeriod, originatedOn, includeInBudget);
        return new Debt(base.id, base.accountId, base.participantId, base.originExpenseId, base.sourceType, base.name, base.description,
                base.totalAmount, base.scheduledTotalAmount, base.remainingBalance, base.installmentCount, base.installmentAmount,
                base.startDate, base.endDate, base.state, base.notes, base.createdAt, base.updatedAt, base.repaymentMode,
                base.periodicInterestRate, base.interestPeriod, base.originatedOn, base.includeInBudget, budgetCategoryId);
    }

    public static Debt createFromInstallmentExpense(
            Long accountId,
            Long participantId,
            Long originExpenseId,
            String name,
            String description,
            Money principalAmount,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate firstInstallmentDate,
            String notes
    ) {
        LocalDate endDate = calculateEndDate(firstInstallmentDate, installmentCount);
        Money scheduledTotal = financedTotal(installmentAmount, installmentCount, principalAmount);
        return new Debt(null, accountId, participantId, originExpenseId, DebtSourceType.INSTALLMENT_EXPENSE, name, description, principalAmount, scheduledTotal, principalAmount, installmentCount, installmentAmount, firstInstallmentDate, endDate, DebtState.ACTIVE, notes, null, null, DebtRepaymentMode.STANDARD, null, null, null, true);
    }

    public static Debt restore(
            Long id,
            Long accountId,
            Long participantId,
            Long originExpenseId,
            DebtSourceType sourceType,
            String name,
            String description,
            Money totalAmount,
            Money scheduledTotalAmount,
            Money remainingBalance,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate endDate,
            DebtState state,
            String notes,
            Instant createdAt,
            Instant updatedAt
    ) {
        return restore(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt, DebtRepaymentMode.STANDARD, null, null, null, false);
    }

    public static Debt restore(
            Long id,
            Long accountId,
            Long participantId,
            Long originExpenseId,
            DebtSourceType sourceType,
            String name,
            String description,
            Money totalAmount,
            Money scheduledTotalAmount,
            Money remainingBalance,
            Integer installmentCount,
            Money installmentAmount,
            LocalDate startDate,
            LocalDate endDate,
            DebtState state,
            String notes,
            Instant createdAt,
            Instant updatedAt,
            DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod,
            LocalDate originatedOn
    ) {
        return restore(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, false);
    }

    public static Debt restore(
            Long id, Long accountId, Long participantId, Long originExpenseId, DebtSourceType sourceType,
            String name, String description, Money totalAmount, Money scheduledTotalAmount, Money remainingBalance,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate endDate, DebtState state,
            String notes, Instant createdAt, Instant updatedAt, DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate, DebtInterestPeriod interestPeriod, LocalDate originatedOn,
            boolean includeInBudget
    ) {
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget);
    }

    public static Debt restore(
            Long id, Long accountId, Long participantId, Long originExpenseId, DebtSourceType sourceType,
            String name, String description, Money totalAmount, Money scheduledTotalAmount, Money remainingBalance,
            Integer installmentCount, Money installmentAmount, LocalDate startDate, LocalDate endDate, DebtState state,
            String notes, Instant createdAt, Instant updatedAt, DebtRepaymentMode repaymentMode,
            BigDecimal periodicInterestRate, DebtInterestPeriod interestPeriod, LocalDate originatedOn,
            boolean includeInBudget, Long budgetCategoryId
    ) {
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount,
                remainingBalance, installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt,
                repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    public Debt cancel() {
        ensureActive();
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate, DebtState.CANCELLED, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    public Debt applyPayment(Money paymentAmount) {
        ensurePayable();
        Money resolvedPaymentAmount = requireNonNegativeAmount(paymentAmount, "DEBT_PAYMENT_AMOUNT_INVALID", "Debt payment amount cannot be negative and must be in COP.");
        if (resolvedPaymentAmount.amount().compareTo(remainingBalance.amount()) > 0) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE", "Debt payment exceeds remaining balance.");
        }
        BigDecimal newRemainingAmount = remainingBalance.amount().subtract(resolvedPaymentAmount.amount());
        Money newRemainingBalance = Money.cop(newRemainingAmount);
        DebtState newState = newRemainingAmount.signum() == 0 ? DebtState.PAID : DebtState.ACTIVE;
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, newRemainingBalance, installmentCount, installmentAmount, startDate, endDate, newState, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    public Debt revertPayment(Money paymentAmount) {
        if (state == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("DEBT_CANCELLED", "Debt is cancelled.");
        }
        Money resolvedAmount = requireNonNegativeAmount(paymentAmount, "DEBT_PAYMENT_AMOUNT_INVALID", "Debt payment amount cannot be negative and must be in COP.");
        BigDecimal newRemainingAmount = remainingBalance.amount().add(resolvedAmount.amount());
        if (newRemainingAmount.compareTo(totalAmount.amount()) > 0) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_REVERT_EXCEEDS_TOTAL", "Reverting the payment would exceed the debt total amount.");
        }
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount, scheduledTotalAmount, Money.cop(newRemainingAmount), installmentCount, installmentAmount, startDate, endDate, DebtState.ACTIVE, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    /**
     * Interest-only debt (EF-05): manual, no instalments, mandatory periodic rate, optional due date. The total is the
     * initial principal. {@code startDate} is the operational date the history starts in the system, not the disbursement date.
     */
    public static Debt createInterestOnly(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes,
            BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod,
            LocalDate originatedOn
    ) {
        return createInterestOnly(accountId, participantId, name, description, totalAmount, startDate, dueDate, notes, periodicInterestRate, interestPeriod, originatedOn, null, null);
    }

    /** Same as above, but instalment data coming from a request is rejected (DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED). */
    public static Debt createInterestOnly(
            Long accountId,
            Long participantId,
            String name,
            String description,
            Money totalAmount,
            LocalDate startDate,
            LocalDate dueDate,
            String notes,
            BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod,
            LocalDate originatedOn,
            Integer installmentCount,
            Money installmentAmount
    ) {
        return new Debt(null, accountId, participantId, null, DebtSourceType.MANUAL, name, description, totalAmount, totalAmount, totalAmount, installmentCount, installmentAmount, startDate, dueDate, DebtState.ACTIVE, notes, null, null, DebtRepaymentMode.INTEREST_ONLY, periodicInterestRate, interestPeriod, originatedOn);
    }

    public static Debt createInterestOnly(
            Long accountId, Long participantId, String name, String description, Money totalAmount,
            LocalDate startDate, LocalDate dueDate, String notes, BigDecimal periodicInterestRate,
            DebtInterestPeriod interestPeriod, LocalDate originatedOn, Integer installmentCount,
            Money installmentAmount, boolean includeInBudget
    ) {
        return new Debt(null, accountId, participantId, null, DebtSourceType.MANUAL, name, description, totalAmount, totalAmount, totalAmount, installmentCount, installmentAmount, startDate, dueDate, DebtState.ACTIVE, notes, null, null, DebtRepaymentMode.INTEREST_ONLY, periodicInterestRate, interestPeriod, originatedOn, includeInBudget);
    }

    public boolean isInterestOnly() {
        return repaymentMode == DebtRepaymentMode.INTEREST_ONLY;
    }

    /** Informative expected interest of one period over the current balance (null for scheduled debts). */
    public BigDecimal expectedInterest() {
        return isInterestOnly() ? DebtInterestCalculator.expectedInterest(remainingBalance.amount(), periodicInterestRate) : null;
    }

    /** Additional disbursement: total and remaining balance grow by the same amount. */
    public Debt increaseCapital(Money amount) {
        ensureInterestOnly();
        if (state == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DEBT_CANCELLED", "Capital cannot be added to a cancelled debt.");
        }
        if (state == DebtState.PAID) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DEBT_PAID", "Capital cannot be added to a debt that is already paid.");
        }
        ensurePayable();
        Money resolved = requirePositiveAmount(amount, "CAPITAL_MOVEMENT_AMOUNT_INVALID", "Capital movement amount must be greater than zero in COP.");
        Money newTotal = totalAmount.plus(resolved);
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, newTotal, newTotal, remainingBalance.plus(resolved), installmentCount, installmentAmount, startDate, endDate, state, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    /** Cancels a disbursement: allowed only while the pending capital still covers it (total - amount >= amortized capital). */
    public Debt decreaseCapital(Money amount) {
        ensureInterestOnly();
        ensureActive();
        Money resolved = requirePositiveAmount(amount, "CAPITAL_MOVEMENT_AMOUNT_INVALID", "Capital movement amount must be greater than zero in COP.");
        if (resolved.amount().compareTo(remainingBalance.amount()) > 0) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE", "The disbursement cannot be cancelled because the capital already amortized would exceed the new total.");
        }
        Money newTotal = totalAmount.minus(resolved);
        Money newRemaining = remainingBalance.minus(resolved);
        DebtState newState = newRemaining.isZero() ? DebtState.PAID : state;
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, newTotal, newTotal, newRemaining, installmentCount, installmentAmount, startDate, endDate, newState, notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, includeInBudget, budgetCategoryId);
    }

    public void ensureInterestOnly() {
        if (!isInterestOnly()) {
            throw new BusinessRuleViolationException("DEBT_NOT_INTEREST_ONLY", "The debt is not in INTEREST_ONLY repayment mode.");
        }
    }

    public void ensureActive() {
        if (state == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("DEBT_ALREADY_CANCELLED", "Debt is already cancelled.");
        }
        if (state != DebtState.ACTIVE) {
            throw new BusinessRuleViolationException("DEBT_NOT_ACTIVE", "Debt is not active.");
        }
    }

    private void ensurePayable() {
        if (state == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("DEBT_CANCELLED", "Debt is cancelled.");
        }
        if (state == DebtState.PAID) {
            throw new BusinessRuleViolationException("DEBT_ALREADY_PAID", "Debt is already paid.");
        }
        if (state != DebtState.ACTIVE) {
            throw new BusinessRuleViolationException("DEBT_NOT_ACTIVE", "Debt is not active.");
        }
    }

    public static LocalDate calculateEndDate(LocalDate startDate, Integer installmentCount) {
        LocalDate resolvedStartDate = requireStartDate(startDate);
        Integer resolvedInstallmentCount = validateInstallmentCount(installmentCount, DebtSourceType.INSTALLMENT_EXPENSE);
        return resolvedStartDate.plusMonths(resolvedInstallmentCount);
    }

    public Long id() { return id; }
    public Long accountId() { return accountId; }
    public Long participantId() { return participantId; }
    public Long originExpenseId() { return originExpenseId; }
    public DebtSourceType sourceType() { return sourceType; }
    public String name() { return name; }
    public String description() { return description; }
    public Money totalAmount() { return totalAmount; }
    public Money scheduledTotalAmount() { return scheduledTotalAmount; }
    public Money remainingBalance() { return remainingBalance; }
    public Integer installmentCount() { return installmentCount; }
    public Money installmentAmount() { return installmentAmount; }
    public LocalDate startDate() { return startDate; }
    public LocalDate endDate() { return endDate; }
    public DebtState state() { return state; }
    public String notes() { return notes; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public DebtRepaymentMode repaymentMode() { return repaymentMode; }
    public BigDecimal periodicInterestRate() { return periodicInterestRate; }
    public DebtInterestPeriod interestPeriod() { return interestPeriod; }
    public LocalDate originatedOn() { return originatedOn; }
    public boolean includeInBudget() { return includeInBudget; }
    public Long budgetCategoryId() { return budgetCategoryId; }

    public Debt withBudgetPlan(boolean include, Long categoryId) {
        return new Debt(id, accountId, participantId, originExpenseId, sourceType, name, description, totalAmount,
                scheduledTotalAmount, remainingBalance, installmentCount, installmentAmount, startDate, endDate, state,
                notes, createdAt, updatedAt, repaymentMode, periodicInterestRate, interestPeriod, originatedOn, include, categoryId);
    }

    private void validateSourceConsistency() {
        if (sourceType == DebtSourceType.MANUAL && originExpenseId != null) {
            throw new BusinessRuleViolationException("DEBT_SOURCE_INVALID", "Manual debt cannot have origin expense.");
        }
        if (sourceType == DebtSourceType.INSTALLMENT_EXPENSE && originExpenseId == null) {
            throw new BusinessRuleViolationException("DEBT_SOURCE_INVALID", "Installment expense debt requires origin expense.");
        }
        if (sourceType == DebtSourceType.INSTALLMENT_EXPENSE && (installmentCount == null || installmentAmount == null)) {
            throw new BusinessRuleViolationException("DEBT_SOURCE_INVALID", "Installment expense debt requires installment data.");
        }
    }

    private void validateInterestOnlyConsistency() {
        if (repaymentMode != DebtRepaymentMode.INTEREST_ONLY) {
            return;
        }
        if (sourceType != DebtSourceType.MANUAL) {
            throw new BusinessRuleViolationException("DEBT_SOURCE_INVALID", "Interest-only debts must be manual.");
        }
        if (installmentCount != null || installmentAmount != null) {
            throw new BusinessRuleViolationException("DEBT_INTEREST_ONLY_INSTALLMENTS_NOT_ALLOWED", "Interest-only debts cannot have installment count or installment amount.");
        }
    }

    private static BigDecimal normalizeRate(BigDecimal rate, DebtRepaymentMode mode) {
        if (mode != DebtRepaymentMode.INTEREST_ONLY) {
            if (rate != null) {
                throw new BusinessRuleViolationException("DEBT_INTEREST_RATE_INVALID", "A periodic interest rate is only allowed for interest-only debts.");
            }
            return null;
        }
        if (rate == null || rate.signum() <= 0 || rate.compareTo(BigDecimal.ONE) > 0 || rate.stripTrailingZeros().scale() > DebtInterestCalculator.RATE_SCALE) {
            throw new BusinessRuleViolationException("DEBT_INTEREST_RATE_INVALID", "The periodic interest rate must be greater than 0 and at most 1 (fraction, up to 6 decimals).");
        }
        return rate.setScale(DebtInterestCalculator.RATE_SCALE, java.math.RoundingMode.UNNECESSARY);
    }

    private static DebtInterestPeriod resolveInterestPeriod(DebtInterestPeriod period, DebtRepaymentMode mode) {
        if (mode != DebtRepaymentMode.INTEREST_ONLY) {
            return null;
        }
        return period == null ? DebtInterestPeriod.MONTHLY : period;
    }

    private static Long requireId(Long value, String code, String message) {
        if (value == null) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value;
    }

    private static DebtSourceType requireSource(DebtSourceType value) {
        if (value == null) {
            throw new BusinessRuleViolationException("DEBT_SOURCE_INVALID", "Debt source is required.");
        }
        return value;
    }

    private static DebtState requireState(DebtState value) {
        if (value == null) {
            throw new BusinessRuleViolationException("DEBT_STATE_REQUIRED", "Debt state is required.");
        }
        return value;
    }

    private static Money requirePositiveAmount(Money value, String code, String message) {
        if (value == null || value.amount() == null || value.amount().compareTo(BigDecimal.ZERO) <= 0 || value.currency() != CurrencyCode.COP) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value;
    }

    private static Money requireNonNegativeAmount(Money value, String code, String message) {
        if (value == null || value.amount() == null || value.amount().compareTo(BigDecimal.ZERO) < 0 || value.currency() != CurrencyCode.COP) {
            throw new BusinessRuleViolationException(code, message);
        }
        return value;
    }

    private static Money requireRemainingBalance(Money remaining, Money total) {
        Money resolved = remaining == null ? total : remaining;
        if (resolved.currency() != total.currency() || resolved.amount().compareTo(BigDecimal.ZERO) < 0 || resolved.amount().compareTo(total.amount()) > 0) {
            throw new BusinessRuleViolationException("DEBT_AMOUNT_INVALID", "Debt remaining balance is invalid.");
        }
        return resolved;
    }

    private static Money requireScheduledTotalAmount(Money scheduled, Money total) {
        Money resolved = scheduled == null ? total : scheduled;
        if (resolved.currency() != total.currency() || resolved.amount().compareTo(total.amount()) < 0) {
            throw new BusinessRuleViolationException("DEBT_SCHEDULED_TOTAL_INVALID", "Debt scheduled total amount cannot be lower than debt total amount.");
        }
        return resolved;
    }

    private static Money scheduledTotalAmount(Money totalAmount, Integer installmentCount, Money installmentAmount) {
        if (installmentCount == null || installmentAmount == null) {
            return totalAmount;
        }
        return financedTotal(installmentAmount, installmentCount, totalAmount);
    }

    private static Money financedTotal(Money installmentAmount, Integer installmentCount, Money principalAmount) {
        BigDecimal financedAmount = installmentAmount.amount().multiply(BigDecimal.valueOf(installmentCount));
        if (financedAmount.compareTo(principalAmount.amount()) < 0) {
            throw new BusinessRuleViolationException("DEBT_SCHEDULED_TOTAL_INVALID", "Debt scheduled total amount cannot be lower than debt total amount.");
        }
        return Money.cop(financedAmount);
    }

    private static Integer validateInstallmentCount(Integer value, DebtSourceType sourceType) {
        if (value == null) {
            if (sourceType == DebtSourceType.INSTALLMENT_EXPENSE) {
                throw new BusinessRuleViolationException("DEBT_INSTALLMENT_COUNT_INVALID", "Debt installment count is required.");
            }
            return null;
        }
        if (value <= 0) {
            throw new BusinessRuleViolationException("DEBT_INSTALLMENT_COUNT_INVALID", "Debt installment count must be greater than zero.");
        }
        return value;
    }

    private static Money validateInstallmentAmount(Money value, DebtSourceType sourceType) {
        if (value == null) {
            if (sourceType == DebtSourceType.INSTALLMENT_EXPENSE) {
                throw new BusinessRuleViolationException("DEBT_INSTALLMENT_AMOUNT_INVALID", "Debt installment amount is required.");
            }
            return null;
        }
        return requirePositiveAmount(value, "DEBT_INSTALLMENT_AMOUNT_INVALID", "Debt installment amount must be greater than zero in COP.");
    }

    private static LocalDate requireStartDate(LocalDate value) {
        if (value == null) {
            throw new BusinessRuleViolationException("DEBT_DATE_INVALID", "Debt start date is required.");
        }
        return value;
    }
}
