package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.application.command.ReceivableCommands.MovementSpec;
import com.easyfinance.receivables.application.port.out.ReceivableRepositoryPorts.ReferencePort;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashNoneReason;
import com.easyfinance.receivables.domain.CashReference;
import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.MovementStatus;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.PartialDate;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Set;

/**
 * Shape and cash rules of a ledger movement. A movement with a real cash effect must carry everything EF-09 will need (exact date,
 * payment method, participant); NONE is never a shortcut for missing data: it needs an explicit reason (and notes where required).
 */
@Component
public class MovementRules {

    private static final int NOTES_MAX = 1000;

    private final ReceivablesClock clock;
    private final ReferencePort references;

    public MovementRules(ReceivablesClock clock, ReferencePort references) {
        this.clock = clock;
        this.references = references;
    }

    /** Builds the (not yet persisted) movement or fails with the business error of the first violated rule. */
    public MovementRecord draft(Long accountId, Long receivableId, MovementSpec s, Set<MovementType> allowedTypes, Long replacesMovementId) {
        if (s == null || s.type() == null) {
            throw new BusinessRuleViolationException("MOVEMENT_TYPE_INVALID", "A movement type is required.");
        }
        if (!allowedTypes.contains(s.type())) {
            throw new BusinessRuleViolationException("MOVEMENT_TYPE_INVALID", "Movement type " + s.type() + " is not allowed here.");
        }
        BigDecimal capital = Amounts.money(s.capitalAmount(), "capitalAmount");
        BigDecimal interest = Amounts.money(s.interestAmount(), "interestAmount");
        if (s.type() == MovementType.COLLECTION) {
            if (capital == null || interest == null) {
                throw new BusinessRuleViolationException("COLLECTION_AMOUNTS_REQUIRED", "A collection must state capitalAmount and interestAmount explicitly (0 is allowed in one of them).");
            }
            if (capital.signum() == 0 && interest.signum() == 0) {
                throw new BusinessRuleViolationException("COLLECTION_AMOUNTS_INVALID", "A collection needs capital or interest greater than zero.");
            }
        } else {
            if (capital == null || capital.signum() <= 0) {
                throw new BusinessRuleViolationException("MOVEMENT_AMOUNT_INVALID", "capitalAmount must be greater than zero.");
            }
            if (interest != null && interest.signum() != 0) {
                throw new BusinessRuleViolationException("MOVEMENT_AMOUNT_INVALID", "Only a collection can carry interest.");
            }
            interest = BigDecimal.ZERO.setScale(2);
        }
        PartialDate when = PartialDate.of(s.date(), s.datePrecision());
        if (when.isFuture(clock.today())) {
            throw new BusinessRuleViolationException("MOVEMENT_DATE_FUTURE", "A movement records something that already happened; its date cannot be in the future.");
        }
        String notes = notes(s.notes());
        CashEffect effect = s.cashEffect();
        CashNoneReason reason = s.cashNoneReason();
        CashReference reference = null;
        boolean anyReference = s.cashReferenceKind() != null || s.cashReferenceId() != null || s.cashReferenceText() != null;
        if (s.type() == MovementType.OPENING_BALANCE) {
            if (effect != null && effect != CashEffect.NONE) {
                throw new BusinessRuleViolationException("CASH_EFFECT_INVALID_FOR_TYPE", "An opening balance never has a cash effect.");
            }
            if (reason != null) {
                throw new BusinessRuleViolationException("CASH_NONE_REASON_NOT_ALLOWED", "An opening balance takes no cash reason.");
            }
            effect = CashEffect.NONE;
        } else {
            if (effect == null) {
                throw new BusinessRuleViolationException("CASH_EFFECT_REQUIRED", "cashEffect is required: state the real cash effect or NONE with a reason.");
            }
            boolean validForType = effect == CashEffect.NONE
                    || (s.type() == MovementType.DISBURSEMENT && effect == CashEffect.CASH_OUTFLOW)
                    || (s.type() == MovementType.COLLECTION && effect == CashEffect.CASH_INFLOW);
            if (!validForType) {
                throw new BusinessRuleViolationException("CASH_EFFECT_INVALID_FOR_TYPE", "cashEffect " + effect + " is not valid for " + s.type() + ".");
            }
            if (effect == CashEffect.NONE) {
                requireNoneReason(reason, notes);
                reference = reference(accountId, reason, s);
            } else {
                if (reason != null) {
                    throw new BusinessRuleViolationException("CASH_NONE_REASON_NOT_ALLOWED", "cashNoneReason only applies when cashEffect is NONE.");
                }
                if (!when.isExact()) {
                    throw new BusinessRuleViolationException("CASH_EFFECT_REQUIRES_EXACT_DATE", "A real cash effect needs an exact date. If the date is not known, the movement cannot be registered as cash.");
                }
                if (s.paymentMethodId() == null) {
                    throw new BusinessRuleViolationException("CASH_EFFECT_REQUIRES_PAYMENT_METHOD", "A real cash effect needs the payment method.");
                }
                if (s.participantId() == null) {
                    throw new BusinessRuleViolationException("CASH_EFFECT_REQUIRES_PARTICIPANT", "A real cash effect needs the participant who gave or received the cash.");
                }
            }
        }
        if (anyReference && reference == null) {
            throw new BusinessRuleViolationException("CASH_REFERENCE_NOT_ALLOWED", "A cash reference only applies to cashEffect NONE with reason ALREADY_RECORDED_ELSEWHERE.");
        }
        if (s.paymentMethodId() != null && !references.paymentMethodActiveInAccount(accountId, s.paymentMethodId())) {
            throw new BusinessRuleViolationException("PAYMENT_METHOD_NOT_ACTIVE", "The payment method is not an active payment method of the account.");
        }
        if (s.participantId() != null && !references.participantActiveInAccount(accountId, s.participantId())) {
            throw new BusinessRuleViolationException("PARTICIPANT_NOT_ACTIVE", "The participant is not an active participant of the account.");
        }
        return new MovementRecord(null, accountId, receivableId, s.type(), capital, interest, when, effect, effect == CashEffect.NONE && s.type() != MovementType.OPENING_BALANCE ? reason : null,
                reference, s.paymentMethodId(), s.participantId(), MovementStatus.ACTIVE, null, null, null, replacesMovementId, notes, null);
    }

    private static void requireNoneReason(CashNoneReason reason, String notes) {
        if (reason == null) {
            throw new BusinessRuleViolationException("CASH_NONE_REASON_REQUIRED", "cashEffect NONE needs an explicit reason; missing data is not a reason.");
        }
        if (reason == CashNoneReason.NON_CASH && (notes == null || notes.length() < 5)) {
            throw new BusinessRuleViolationException("CASH_NONE_NOTES_REQUIRED", "This reason needs notes (at least 5 characters).");
        }
    }

    /**
     * ALREADY_RECORDED_ELSEWHERE needs an explicit reference: an Easy Finance expense/income of the same account (existence is checked, nothing is
     * reconciled) or an external document (text taken as stated, never verified). Every other reason carries no reference.
     */
    private CashReference reference(Long accountId, CashNoneReason reason, MovementSpec s) {
        boolean any = s.cashReferenceKind() != null || s.cashReferenceId() != null || s.cashReferenceText() != null;
        if (reason != CashNoneReason.ALREADY_RECORDED_ELSEWHERE) {
            return null;                       // an unexpected reference is rejected by the caller
        }
        CashReferenceKind kind = s.cashReferenceKind();
        if (kind == null) {
            throw new BusinessRuleViolationException("CASH_REFERENCE_REQUIRED", "ALREADY_RECORDED_ELSEWHERE needs an explicit reference (an Easy Finance record or an external document).");
        }
        String text = CanonicalRequest.text(s.cashReferenceText());
        if (kind == CashReferenceKind.EXTERNAL_DOCUMENT) {
            if (s.cashReferenceId() != null || text == null || text.length() < 5 || text.length() > 200) {
                throw new BusinessRuleViolationException("CASH_REFERENCE_INVALID", "An external reference needs a descriptive text of 5 to 200 characters and no record id.");
            }
            return new CashReference(kind, null, text);
        }
        if (s.cashReferenceId() == null || text != null) {
            throw new BusinessRuleViolationException("CASH_REFERENCE_INVALID", "An Easy Finance reference needs the record id and no free text.");
        }
        boolean found = kind == CashReferenceKind.EF_EXPENSE ? references.expenseExistsInAccount(accountId, s.cashReferenceId())
                : references.incomeExistsInAccount(accountId, s.cashReferenceId());
        if (!found) {
            throw new BusinessRuleViolationException("CASH_REFERENCE_NOT_FOUND", "The referenced expense or income does not exist in this account.");
        }
        return new CashReference(kind, s.cashReferenceId(), null);
    }

    static String notes(String value) {
        String normalized = CanonicalRequest.text(value);
        if (normalized != null && normalized.length() > NOTES_MAX) {
            throw new BusinessRuleViolationException("NOTES_TOO_LONG", "Notes accept at most 1000 characters.");
        }
        return normalized;
    }

    public static String requiredReason(String value) {
        String reason = CanonicalRequest.text(value);
        if (reason == null || reason.length() < 5 || reason.length() > 500) {
            throw new BusinessRuleViolationException("REASON_REQUIRED", "A reason of 5 to 500 characters is required.");
        }
        return reason;
    }
}
