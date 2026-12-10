package com.easyfinance.receivables.application.command;

import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.CashReference;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashNoneReason;
import com.easyfinance.receivables.domain.CounterpartyRelationship;
import com.easyfinance.receivables.domain.DatePrecision;
import com.easyfinance.receivables.domain.InterestPolicy;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.Periodicity;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ScheduleKind;
import com.easyfinance.receivables.domain.TermsScope;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Commands of the receivables module (EF-06). Account and path identifiers travel in the command, never in the request body. */
public final class ReceivableCommands {

    private ReceivableCommands() {
    }

    public record CreateCounterparty(Long accountId, String idempotencyKey, String name, CounterpartyRelationship relationship, String notes) {
    }

    public record UpdateCounterparty(Long accountId, Long counterpartyId, String name, CounterpartyRelationship relationship, String notes) {
    }

    /** Deactivate / reactivate a counterparty. */
    public record ChangeCounterpartyStatus(Long accountId, Long counterpartyId, String idempotencyKey) {
    }

    /** Content of a ledger movement (shared by register, replace and preview). */
    public record MovementSpec(
            MovementType type, BigDecimal capitalAmount, BigDecimal interestAmount, LocalDate date, DatePrecision datePrecision,
            CashEffect cashEffect, CashNoneReason cashNoneReason, Long paymentMethodId, Long participantId, String notes,
            CashReferenceKind cashReferenceKind, Long cashReferenceId, String cashReferenceText
    ) {
        /** Movement without a cash reference. */
        public MovementSpec(MovementType type, BigDecimal capitalAmount, BigDecimal interestAmount, LocalDate date, DatePrecision datePrecision,
                            CashEffect cashEffect, CashNoneReason cashNoneReason, Long paymentMethodId, Long participantId, String notes) {
            this(type, capitalAmount, interestAmount, date, datePrecision, cashEffect, cashNoneReason, paymentMethodId, participantId, notes, null, null, null);
        }
    }

    /** Content of a terms version (shared by creation of a receivable, register and correction). */
    public record TermsSpec(
            TermsScope scope, ScheduleKind scheduleKind, Integer agreedInstallmentCount, BigDecimal installmentAmount, Periodicity periodicity,
            InterestPolicy interestPolicy, BigDecimal statedPeriodicRate, LocalDate effectiveDate, DatePrecision effectivePrecision,
            String reason, String notes, Long replacesVersionId
    ) {
    }

    public record CreateReceivable(
            Long accountId, String idempotencyKey, Long counterpartyId, Long ownerParticipantId, String name, String description, String notes,
            BigDecimal reportedOriginalPrincipal, PriorRecoveryEvidence priorRecoveryEvidence, LocalDate originatedDate, DatePrecision originatedPrecision,
            MovementSpec origin, TermsSpec initialTerms
    ) {
    }

    /** PATCH of metadata. Null means "leave as is"; the clear flag removes the reported original principal. */
    public record UpdateReceivable(
            Long accountId, Long receivableId, String name, String description, String notes,
            BigDecimal reportedOriginalPrincipal, boolean clearReportedOriginalPrincipal, PriorRecoveryEvidence priorRecoveryEvidence
    ) {
    }

    public record CancelReceivable(Long accountId, Long receivableId, String idempotencyKey, String reason) {
    }

    public record RegisterMovement(Long accountId, Long receivableId, String idempotencyKey, MovementSpec spec, String previewHash) {
    }

    public record ReplaceMovement(Long accountId, Long receivableId, Long movementId, String idempotencyKey, MovementSpec spec, String reason, String previewHash) {
    }

    public record CancelMovement(Long accountId, Long receivableId, Long movementId, String idempotencyKey, String reason) {
    }

    /** Dry run of a registration (targetMovementId null) or of a replacement (targetMovementId + reason set). */
    public record PreviewMovement(Long accountId, Long receivableId, Long targetMovementId, MovementSpec spec, String reason) {
    }

    public record RegisterTerms(Long accountId, Long receivableId, String idempotencyKey, TermsSpec spec) {
    }

    public record VoidTerms(Long accountId, Long receivableId, Long versionId, String idempotencyKey, String reason) {
    }
}
