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
    private final CapitalMovementCash cash;

    private DebtCapitalMovement(
            Long id, Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, CapitalMovementStatus status,
            String notes, Instant createdAt, String idempotencyKey, CapitalMovementCash cash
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
        CapitalMovementCash resolvedCash = cash == null ? CapitalMovementCash.EMPTY : cash;
        if (resolvedCashEffect == CapitalMovementCashEffect.CASH_INFLOW) {
            // "cash ready" (EF-09): everything needed to place the money in a financial account
            if (movementDate == null || resolvedPrecision != CapitalMovementDatePrecision.EXACT
                    || resolvedCash.paymentMethodId() == null || resolvedCash.participantId() == null) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_NOT_READY",
                        "A cash inflow requires an exact movement date, the payment method that received the money and the participant.");
            }
            if (resolvedCash.noneReason() != null || resolvedCash.incomeReferenceId() != null) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_REFERENCE_INVALID", "A cash inflow cannot declare a reason for having no cash or a reference to an income.");
            }
        } else {
            if (resolvedCash.paymentMethodId() != null || resolvedCash.participantId() != null) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_DATA_NOT_ALLOWED", "paymentMethodId and participantId are only allowed with cashEffect CASH_INFLOW.");
            }
            boolean recordedElsewhere = resolvedCash.noneReason() == CapitalMovementNoneReason.ALREADY_RECORDED_ELSEWHERE;
            if (recordedElsewhere != (resolvedCash.incomeReferenceId() != null) || (resolvedCash.incomeReferenceId() != null && resolvedCash.incomeReferenceId() <= 0)) {
                throw new BusinessRuleViolationException("CAPITAL_MOVEMENT_CASH_REFERENCE_INVALID",
                        "ALREADY_RECORDED_ELSEWHERE requires the id of the income where the loan was recorded, and no other reason carries a reference.");
            }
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
        this.cash = resolvedCash;
    }

    public static DebtCapitalMovement initialPrincipal(
            Long accountId, Long debtId, Money amount, LocalDate movementDate, CapitalMovementDatePrecision datePrecision, String notes
    ) {
        return new DebtCapitalMovement(null, accountId, debtId, CapitalMovementType.INITIAL_PRINCIPAL, amount, movementDate,
                datePrecision, CapitalMovementCashEffect.NONE, CapitalMovementStatus.ACTIVE, notes, null, null, null);
    }

    /** Without cash data: a CASH_INFLOW built through here is never "cash ready" and is rejected (CAPITAL_MOVEMENT_CASH_NOT_READY). */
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
        return additionalDisbursement(accountId, debtId, amount, movementDate, datePrecision, cashEffect, notes, idempotencyKey, CapitalMovementCash.EMPTY);
    }

    /** EF-09: with the cash data (payment method / participant for a CASH_INFLOW; reason or income reference for a movement without cash). */
    public static DebtCapitalMovement additionalDisbursement(
            Long accountId, Long debtId, Money amount, LocalDate movementDate, CapitalMovementDatePrecision datePrecision,
            CapitalMovementCashEffect cashEffect, String notes, String idempotencyKey, CapitalMovementCash cash
    ) {
        return new DebtCapitalMovement(null, accountId, debtId, CapitalMovementType.ADDITIONAL_DISBURSEMENT, amount, movementDate,
                datePrecision, cashEffect, CapitalMovementStatus.ACTIVE, notes, null, idempotencyKey, cash);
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
        return restore(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, status, notes, createdAt, idempotencyKey, CapitalMovementCash.EMPTY);
    }

    public static DebtCapitalMovement restore(
            Long id, Long accountId, Long debtId, CapitalMovementType movementType, Money amount, LocalDate movementDate,
            CapitalMovementDatePrecision datePrecision, CapitalMovementCashEffect cashEffect, CapitalMovementStatus status,
            String notes, Instant createdAt, String idempotencyKey, CapitalMovementCash cash
    ) {
        return new DebtCapitalMovement(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, status, notes, createdAt, idempotencyKey, cash);
    }

    /** Same content (type, amount, date, precision, cash effect, notes) as another request: used to tell an idempotent retry from a conflicting reuse of the key. */
    public boolean hasSameContentAs(DebtCapitalMovement other) {
        return movementType == other.movementType
                && amount.amount().compareTo(other.amount.amount()) == 0
                && java.util.Objects.equals(movementDate, other.movementDate)
                && datePrecision == other.datePrecision
                && cashEffect == other.cashEffect
                && java.util.Objects.equals(cash, other.cash)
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
        return new DebtCapitalMovement(id, accountId, debtId, movementType, amount, movementDate, datePrecision, cashEffect, CapitalMovementStatus.CANCELLED, notes, createdAt, idempotencyKey, cash);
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
    public CapitalMovementCash cash() { return cash; }
}
