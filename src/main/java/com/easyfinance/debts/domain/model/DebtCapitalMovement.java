package com.easyfinance.debts.domain.model;

import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** A capital movement of an INTEREST_ONLY debt: the initial principal or an additional disbursement. Append-only. */
public final class DebtCapitalMovement {

    private final Long id;
    private final Long accountId;
    private final Long debtId;
    private final CapitalMovementType movementType;
    private final Money amount;
    private final LocalDate movementDate;
    private final CapitalMovementDatePrecision datePrecision;
    private final CapitalMovementCashEffect cashEffect;
    private final CapitalMovementStatus status;
    private final String notes;
    private final Instant createdAt;
    private final String idempotencyKey;

    private DebtCapitalMovement(
            Long id, Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, CapitalMovementStatus status,
            String notes, Instant createdAt, String idempotencyKey
    ) {
        if (accountId == null || debtId == null) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DEBT_REQUIRED", "Account and debt are required.");
        }
        if (movementType == null) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_TYPE_INVALID", "Capital movement type is required.");
        }
        if (amount == null || amount.amount().compareTo(BigDecimal.ZERO) <= 0 || amount.currency() != CurrencyCode.COP) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_AMOUNT_INVALID", "Capital movement amount must be greater than zero in COP.");
        }
        CapitalMovementDatePrecision resolvedPrecision = datePrecision == null ? CapitalMovementDatePrecision.UNKNOWN : datePrecision;
        CapitalMovementCashEffect resolvedCashEffect = cashEffect == null ? CapitalMovementCashEffect.NONE : cashEffect;
        if (resolvedPrecision == CapitalMovementDatePrecision.EXACT && movementDate == null) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DATE_INVALID", "An exact capital movement date is required when the precision is EXACT.");
        }
        if (resolvedCashEffect == CapitalMovementCashEffect.CASH_INFLOW
                && (movementDate == null || resolvedPrecision != CapitalMovementDatePrecision.EXACT)) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_DATE_INVALID", "A cash inflow requires an exact movement date.");
        }
        this.id = id;
        this.accountId = accountId;
        this.debtId = debtId;
        this.movementType = movementType;
        this.amount = amount;
        this.movementDate = movementDate;
        this.datePrecision = resolvedPrecision;
        this.cashEffect = resolvedCashEffect;
        this.status = status == null ? CapitalMovementStatus.ACTIVE : status;
        this.notes = DebtText.normalizeNotes(notes);
        this.createdAt = createdAt;
        this.idempotencyKey = idempotencyKey;
    }

    public static DebtCapitalMovement initialPrincipal(
            Long accountId, Long debtId, Money amount, LocalDate movementDate, CapitalMovementDatePrecision datePrecision, String notes
    ) {
        return new DebtCapitalMovement(null, accountId, debtId, CapitalMovementType.INITIAL_PRINCIPAL, amount, movementDate,
                datePrecision, CapitalMovementCashEffect.NONE, CapitalMovementStatus.ACTIVE, notes, null, null);
    }

    /** Phase 1: only cash effect NONE is accepted; a cash inflow is rejected and no income is generated. */
    public static DebtCapitalMovement additionalDisbursement(
            Long accountId, Long debtId, Money amount, LocalDate movementDate, CapitalMovementDatePrecision datePrecision,
            CapitalMovementCashEffect cashEffect, String notes
    ) {
        return additionalDisbursement(accountId, debtId, amount, movementDate, datePrecision, cashEffect, notes, null);
    }

    public static DebtCapitalMovement additionalDisbursement(
            Long accountId, Long debtId, Money amount, LocalDate movementDate, CapitalMovementDatePrecision datePrecision,
            CapitalMovementCashEffect cashEffect, String notes, String idempotencyKey
    ) {
        if (cashEffect == CapitalMovementCashEffect.CASH_INFLOW) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_INFLOW_NOT_SUPPORTED", "Capital movements with a cash inflow are not supported yet.");
        }
        return new DebtCapitalMovement(null, accountId, debtId, CapitalMovementType.ADDITIONAL_DISBURSEMENT, amount, movementDate,
                datePrecision, cashEffect, CapitalMovementStatus.ACTIVE, notes, null, idempotencyKey);
    }

    public static DebtCapitalMovement restore(
            Long id, Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, CapitalMovementStatus status,
            String notes, Instant createdAt
    ) {
        return restore(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, status, notes, createdAt, null);
    }

    public static DebtCapitalMovement restore(
            Long id, Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, CapitalMovementStatus status,
            String notes, Instant createdAt, String idempotencyKey
    ) {
        return new DebtCapitalMovement(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, status, notes, createdAt, idempotencyKey);
    }

    /** Same content (type, amount, date, precision, cash effect, notes) as another request: used to tell an idempotent retry from a conflicting reuse of the key. */
    public boolean hasSameContentAs(DebtCapitalMovement other) {
        return movementType == other.movementType
                && amount.amount().compareTo(other.amount.amount()) == 0
                && java.util.Objects.equals(movementDate, other.movementDate)
                && datePrecision == other.datePrecision
                && cashEffect == other.cashEffect
                && java.util.Objects.equals(notes, other.notes);
    }

    /** Only active additional disbursements can be cancelled; the initial principal never is. */
    public DebtCapitalMovement cancel() {
        if (movementType == CapitalMovementType.INITIAL_PRINCIPAL) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE", "The initial principal cannot be cancelled.");
        }
        if (status == CapitalMovementStatus.CANCELLED) {
            throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_ALREADY_CANCELLED", "Capital movement is already cancelled.");
        }
        return new DebtCapitalMovement(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, CapitalMovementStatus.CANCELLED, notes, createdAt, idempotencyKey);
    }

    public Long id() { return id; }
    public Long accountId() { return accountId; }
    public Long debtId() { return debtId; }
    public CapitalMovementType movementType() { return movementType; }
    public Money amount() { return amount; }
    public LocalDate movementDate() { return movementDate; }
    public CapitalMovementDatePrecision datePrecision() { return datePrecision; }
    public CapitalMovementCashEffect cashEffect() { return cashEffect; }
    public CapitalMovementStatus status() { return status; }
    public String notes() { return notes; }
    public Instant createdAt() { return createdAt; }
    public String idempotencyKey() { return idempotencyKey; }
}
