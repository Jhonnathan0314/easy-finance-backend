package com.easyfinance.receivables.application.response;

import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.CashReference;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashNoneReason;
import com.easyfinance.receivables.domain.CounterpartyRelationship;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.DatePrecision;
import com.easyfinance.receivables.domain.InterestPolicy;
import com.easyfinance.receivables.domain.MovementStatus;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.Periodicity;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.receivables.domain.ScheduleKind;
import com.easyfinance.receivables.domain.TermsScope;
import com.easyfinance.receivables.domain.TermsStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Responses of the receivables module (EF-06). */
public final class ReceivableResponses {

    private ReceivableResponses() {
    }

    public record PartialDateView(LocalDate date, DatePrecision precision) {
    }

    public record CounterpartyView(Long id, String name, CounterpartyRelationship relationship, String notes, CounterpartyStatus status,
                                   Instant createdAt, Instant updatedAt) {
    }

    public record CounterpartyResult(CounterpartyView counterparty, boolean replayed) {
    }

    /** Difference between the reported original principal and the opening balance. Informational only; never part of any balance. */
    public record PriorRecoveryView(BigDecimal amount, PriorRecoveryEvidence evidence, boolean informational, String label) {
    }

    public record AmountsView(
            BigDecimal reportedOriginalPrincipal, BigDecimal openingPrincipal, BigDecimal disbursedPrincipalRegistered,
            BigDecimal recoveredPrincipalRegistered, BigDecimal interestCollectedRegistered, BigDecimal outstandingPrincipal,
            PriorRecoveryView priorRecoveryInferred
    ) {
    }

    public record TermsView(
            Long id, Long receivableId, int versionNumber, int logicalPosition, TermsScope scope, ScheduleKind scheduleKind,
            Integer agreedInstallmentCount, BigDecimal installmentAmount, Periodicity periodicity, InterestPolicy interestPolicy,
            BigDecimal statedPeriodicRate, PartialDateView effective, String reason, String notes, TermsStatus status,
            Instant voidedAt, String voidReason, Long replacesVersionId, Instant createdAt
    ) {
    }

    public record ReceivableView(
            Long id, Long counterpartyId, String counterpartyName, Long ownerParticipantId, String name, String description, String notes,
            ReceivableState state, AmountsView amounts, PartialDateView originated, long ledgerRevision, Instant cancelledAt, String cancelReason,
            TermsView originalTerms, TermsView currentTerms, Instant createdAt, Instant updatedAt, Instant generatedAt
    ) {
    }

    public record ReceivableResult(ReceivableView receivable, boolean replayed) {
    }

    public record MovementView(
            Long id, Long receivableId, MovementType type, BigDecimal capitalAmount, BigDecimal interestAmount, PartialDateView date,
            CashEffect cashEffect, CashNoneReason cashNoneReason, Long paymentMethodId, Long participantId, MovementStatus status,
            CancelKind cancelKind, Instant cancelledAt, String cancelReason, Long replacesMovementId, String notes,
            boolean cashIncludedInGeneralCashflow, Instant createdAt, CashReferenceKind cashReferenceKind, Long cashReferenceId, String cashReferenceText
    ) {
    }

    /** {@code replaced} is only set by a replacement; {@code warnings} are non-blocking (e.g. CHRONOLOGY_INCONCLUSIVE). */
    public record MovementResult(MovementView movement, MovementView replaced, ReceivableView receivable, List<String> warnings, boolean replayed) {
    }

    public record PreviewResult(
            boolean valid, BigDecimal resultingOutstandingPrincipal, ReceivableState resultingState, List<String> warnings, String cashEffectNotice,
            String previewHash, long ledgerRevision, Instant generatedAt
    ) {
    }

    public record TermsResult(TermsView terms, TermsView voided, boolean replayed) {
    }

    public record PageResult<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
    }

    // ------------------------------------------------------------------------------------------ summary

    public record CountsByState(long active, long paid, long cancelled) {
    }

    public record CurrentTotals(
            BigDecimal openingPrincipal, BigDecimal disbursedPrincipalRegistered, BigDecimal recoveredPrincipalRegistered,
            BigDecimal interestCollectedRegistered, BigDecimal outstandingPrincipal, CountsByState receivablesCount
    ) {
    }

    public record CounterpartyTotals(
            Long counterpartyId, String name, BigDecimal openingPrincipal, BigDecimal disbursedPrincipalRegistered,
            BigDecimal recoveredPrincipalRegistered, BigDecimal interestCollectedRegistered, BigDecimal outstandingPrincipal
    ) {
    }

    public record CurrentBlock(Instant generatedAt, String label, boolean notLiquidity, CurrentTotals totals, List<CounterpartyTotals> byCounterparty) {
    }

    public record MovementAmounts(BigDecimal disbursementsRegistered, BigDecimal principalRecoveredRegistered, BigDecimal interestCollectedRegistered) {
    }

    public record CashEffectAmounts(CashEffect cashEffect, BigDecimal disbursementsRegistered, BigDecimal principalRecoveredRegistered, BigDecimal interestCollectedRegistered) {
    }

    public record PeriodRow(String period, boolean approximate, MovementAmounts amounts, List<CashEffectAmounts> byCashEffect) {
    }

    public record AmountBucket(long movementsCount, MovementAmounts amounts) {
    }

    public record PeriodBlock(
            LocalDate from, LocalDate to, boolean includedInGeneralCashflow, MovementAmounts confirmedTotals, List<PeriodRow> months,
            AmountBucket yearOnlyWithinRange, AmountBucket partialOverlapWithRange, AmountBucket undated
    ) {
    }

    public record SummaryResponse(CurrentBlock current, PeriodBlock periodMovements) {
    }
}
