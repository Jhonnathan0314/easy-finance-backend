package com.easyfinance.receivables.application.service;

import com.easyfinance.receivables.domain.LedgerMath;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Evaluates a ledger operation WITHOUT writing: the same plan serves the preview and the real operation, so what the user previews is
 * exactly what is validated on confirmation. The final balance is a hard rule; the chronology only blocks when a negative balance is
 * provable with the dates that are actually known.
 */
@Component
public class LedgerPlanner {

    public static final String WARNING_CHRONOLOGY_INCONCLUSIVE = "CHRONOLOGY_INCONCLUSIVE";

    public record Plan(LedgerMath.Aggregates aggregates, ReceivableState state, List<String> warnings) {
    }

    /** Stored aggregates and state must equal what the active movements say; otherwise nothing is written. */
    public void requireConsistent(ReceivableRecord rec, List<MovementRecord> active) {
        LedgerMath.Aggregates computed = LedgerMath.aggregates(active.stream().map(MovementRecord::toEntry).toList());
        boolean sameState = rec.state() == ReceivableState.CANCELLED || rec.state() == computed.derivedState();
        if (!computed.sameAs(rec.aggregates()) || !sameState) {
            throw new BusinessRuleViolationException("RECEIVABLE_INCONSISTENT", "The stored balance does not match the active movements; nothing was written.");
        }
    }

    public Plan planRegister(ReceivableRecord rec, List<MovementRecord> active, MovementRecord draft) {
        requireNotCancelled(rec);
        if (draft.type() == MovementType.DISBURSEMENT && rec.state() == ReceivableState.PAID) {
            throw new BusinessRuleViolationException("RECEIVABLE_PAID", "A settled receivable cannot be extended; register a new receivable.");
        }
        if (draft.type() == MovementType.COLLECTION && draft.capitalAmount().compareTo(rec.principalOutstanding()) > 0) {
            throw new BusinessRuleViolationException("COLLECTION_EXCEEDS_OUTSTANDING", "The collected capital exceeds the outstanding principal.");
        }
        List<MovementRecord> resulting = new ArrayList<>(active);
        resulting.add(draft);
        return finish(resulting, "COLLECTION_EXCEEDS_OUTSTANDING");
    }

    public Plan planCancel(ReceivableRecord rec, List<MovementRecord> active, MovementRecord target) {
        requireNotCancelled(rec);
        requireActiveTarget(target);
        List<MovementRecord> resulting = new ArrayList<>(active);
        resulting.removeIf(m -> m.id().equals(target.id()));
        if (!LedgerMath.hasOrigin(entries(resulting))) {
            throw new BusinessRuleViolationException("RECEIVABLE_REQUIRES_ORIGIN_MOVEMENT",
                    "A receivable must keep its opening balance or a disbursement. Cancel the receivable instead, or replace the movement.");
        }
        return finish(resulting, "MOVEMENT_CANCEL_WOULD_MAKE_BALANCE_NEGATIVE");
    }

    public Plan planReplace(ReceivableRecord rec, List<MovementRecord> active, MovementRecord target, MovementRecord draft) {
        requireNotCancelled(rec);
        requireActiveTarget(target);
        if (target.type() != draft.type()) {
            throw new BusinessRuleViolationException("MOVEMENT_REPLACE_TYPE_MISMATCH", "A replacement keeps the type of the movement it replaces.");
        }
        List<MovementRecord> resulting = new ArrayList<>(active);
        resulting.removeIf(m -> m.id().equals(target.id()));
        resulting.add(draft);
        return finish(resulting, "MOVEMENT_REPLACE_WOULD_MAKE_BALANCE_NEGATIVE");
    }

    private Plan finish(List<MovementRecord> resulting, String negativeCode) {
        List<LedgerMath.Entry> entries = entries(resulting);
        LedgerMath.Aggregates aggregates = LedgerMath.aggregates(entries);
        if (aggregates.outstanding().signum() < 0) {
            throw new BusinessRuleViolationException(negativeCode, "The operation would leave a negative outstanding principal.");
        }
        LedgerMath.Chronology chronology = LedgerMath.chronology(entries);
        if (chronology.provablyNegative()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CHRONOLOGY_NEGATIVE_BALANCE",
                    "With the known dates the balance would be negative at some moment: a collection dated before the capital it recovers.");
        }
        List<String> warnings = new ArrayList<>();
        if (chronology.inconclusive()) {
            warnings.add(WARNING_CHRONOLOGY_INCONCLUSIVE);
        }
        return new Plan(aggregates, aggregates.derivedState(), warnings);
    }

    private static void requireNotCancelled(ReceivableRecord rec) {
        if (rec.isCancelled()) {
            throw new BusinessRuleViolationException("RECEIVABLE_CANCELLED", "The receivable is cancelled.");
        }
    }

    private static void requireActiveTarget(MovementRecord target) {
        if (!target.isActive()) {
            throw new com.easyfinance.shared.domain.ConflictException("MOVEMENT_ALREADY_CANCELLED", "The movement is already cancelled.");
        }
    }

    private static List<LedgerMath.Entry> entries(List<MovementRecord> movements) {
        return movements.stream().map(MovementRecord::toEntry).toList();
    }
}
