package com.easyfinance.funds.application.port.out;

import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundMath.Flow;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.domain.FundingMode;
import com.easyfinance.funds.domain.MovementType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persistence of the funds module (account-scoped; composite FKs on the schema side). Writers run inside the caller's transaction.
 * Lock order of every writer: account row FOR SHARE -> idempotency key (advisory) -> fund row FOR UPDATE -> held financial account FOR SHARE -> referenced transfer / expense FOR UPDATE.
 */
public interface FundRepositoryPort {

    // ------------------------------------------------------------------------------------------------ locks
    void lockIdempotencyKey(long accountId, String scope, String key);

    /** FOR UPDATE. */
    Optional<FundRow> lockFund(long accountId, long fundId);

    void lockFinancialAccountShared(long accountId, long financialAccountId);

    // ------------------------------------------------------------------------------------------------ funds
    record FundRow(long id, long accountId, String name, FundKind kind, FundScope scope, Long ownerParticipantId, Long heldFinancialAccountId, BigDecimal targetAmount, LocalDate targetDate,
                   DatePrecision precision, Integer recurrenceMonths, BigDecimal expectedAmount, FundState state, String notes, long version, int renewalCount, Instant createdAt,
                   Instant updatedAt, String requestHash, Long cardFinancialAccountId) {
        public FundRow withCard(Long card) {
            return new FundRow(id, accountId, name, kind, scope, ownerParticipantId, heldFinancialAccountId, targetAmount, targetDate, precision, recurrenceMonths, expectedAmount, state, notes, version, renewalCount, createdAt, updatedAt, requestHash, card);
        }

        public FundRow withTarget(BigDecimal amount, LocalDate date, DatePrecision p, BigDecimal expected, Integer months) {
            return new FundRow(id, accountId, name, kind, scope, ownerParticipantId, heldFinancialAccountId, amount, date, p, months, expected, state, notes, version, renewalCount, createdAt, updatedAt, requestHash, cardFinancialAccountId);
        }

        public FundRow withState(FundState s) {
            return new FundRow(id, accountId, name, kind, scope, ownerParticipantId, heldFinancialAccountId, targetAmount, targetDate, precision, recurrenceMonths, expectedAmount, s, notes, version, renewalCount, createdAt, updatedAt, requestHash, cardFinancialAccountId);
        }

        public FundRow withNameNotes(String n, String nt) {
            return new FundRow(id, accountId, n, kind, scope, ownerParticipantId, heldFinancialAccountId, targetAmount, targetDate, precision, recurrenceMonths, expectedAmount, state, nt, version, renewalCount, createdAt, updatedAt, requestHash, cardFinancialAccountId);
        }

        public FundRow withRenewals(int n) {
            return new FundRow(id, accountId, name, kind, scope, ownerParticipantId, heldFinancialAccountId, targetAmount, targetDate, precision, recurrenceMonths, expectedAmount, state, notes, version, n, createdAt, updatedAt, requestHash, cardFinancialAccountId);
        }
    }

    FundRow insertFund(long accountId, String name, String normalizedName, FundKind kind, FundScope scope, Long owner, Long heldFinancialAccountId, BigDecimal targetAmount, LocalDate targetDate,
                       DatePrecision precision, Integer recurrenceMonths, BigDecimal expectedAmount, String notes, String key, String requestHash, Long by);

    Optional<FundRow> findFund(long accountId, long fundId);

    Optional<FundRow> fundByKey(long accountId, String key);

    List<FundRow> listFunds(long accountId, FundKind kind, FundScope scope, FundState state);

    /** Persists name, notes, target, state, renewalCount of {@code next} and bumps the version / updated_at / closed_at (state CLOSED sets it, otherwise clears it). */
    FundRow saveFund(FundRow next, String normalizedName, Long by);

    boolean liveNameExists(long accountId, String normalizedName, Long exceptId);

    boolean isActiveMember(long accountId, long participantId);

    // ------------------------------------------------------------------------------------------------ target history
    record HistoryRow(long id, long fundId, String changeType, int sequenceNumber, BigDecimal previousTargetAmount, LocalDate previousTargetDate, DatePrecision previousPrecision,
                      BigDecimal previousExpectedAmount, Integer previousRecurrenceMonths, FundState previousState, BigDecimal newTargetAmount, LocalDate newTargetDate, DatePrecision newPrecision,
                      BigDecimal newExpectedAmount, Integer newRecurrenceMonths, BigDecimal balanceAtChange, String reason, Instant changedAt, Long changedBy, String requestHash) {
    }

    HistoryRow insertHistory(long accountId, long fundId, String changeType, int sequence, FundRow previous, FundRow next, BigDecimal balance, String reason, String key, String requestHash, Long by);

    Optional<HistoryRow> historyByKey(long accountId, long fundId, String key);

    List<HistoryRow> history(long accountId, long fundId);

    // ------------------------------------------------------------------------------------------------ movements
    record MovementRow(long id, long fundId, MovementType type, BigDecimal amount, LocalDate date, FundingMode mode, Long transferId, Long expenseId, long participantId, String reason,
                       String status, String cancelReason, Long replacesMovementId, Instant createdAt, Long createdBy, String requestHash, Long cardPaymentTransferId) {
    }

    MovementRow insertMovement(long accountId, long fundId, MovementType type, BigDecimal amount, LocalDate date, FundingMode mode, Long transferId, Long expenseId, long participantId, String reason,
                               Long replacesMovementId, String key, String requestHash, Long by, Long cardPaymentTransferId);

    Optional<MovementRow> findMovement(long accountId, long fundId, long movementId);

    Optional<MovementRow> movementByKey(long accountId, long fundId, String key);

    List<MovementRow> listMovements(long accountId, long fundId, String status, int page, int size);

    long countMovements(long accountId, long fundId, String status);

    void cancelMovement(long accountId, long movementId, String reason, Long by);

    Optional<MovementRow> activeOpening(long accountId, long fundId);

    /** ACTIVE movements of the fund as signed flows (the chronological sequence). */
    List<Flow> activeFlows(long accountId, long fundId);

    /** Balance (active movements dated up to asOf) of every fund of the account. */
    Map<Long, BigDecimal> balancesAt(long accountId, LocalDate asOf);

    // ------------------------------------------------------------------------------------------------ referenced records
    record FaRow(long id, String name, String kind, Long ownerParticipantId, String status) {
    }

    Optional<FaRow> findFinancialAccount(long accountId, long financialAccountId);

    record TransferRef(long id, long fromId, long toId, BigDecimal amount, String status, String kind) {
    }

    /** forUpdate: locks the transfer row (serialises the concurrent contributions that reference it; lock order ... held financial account FOR SHARE -> transfer FOR UPDATE). */
    Optional<TransferRef> findTransfer(long accountId, long transferId, boolean forUpdate);

    /** ACTIVE ASSET_TRANSFERs whose destination is the financial account (newest first), with the name of the origin account. */
    record TransferCandidate(long id, LocalDate date, BigDecimal amount, long fromId, String fromName, String description) {
    }

    List<TransferCandidate> activeAssetTransfersInto(long accountId, long toFinancialAccountId);

    /** ACTIVE LIABILITY_PAYMENT transfers INTO the credit card (newest first) with the name of the origin account (EF-11, additive). */
    List<TransferCandidate> activeLiabilityPaymentsInto(long accountId, long cardFinancialAccountId);

    /** Sum of the ACTIVE TRANSFERRED contributions that reference the transfer, excluding {@code excludeMovementId}. */
    BigDecimal transferReferenced(long accountId, long transferId, Long excludeMovementId);

    /** active: ACTIVE SIMPLE expense that is not a debt payment; effective: EF-03 net amount. Locks the expense row FOR UPDATE (or not). */
    record ExpenseRef(boolean active, BigDecimal effective) {
    }

    Optional<ExpenseRef> findExpense(long accountId, long expenseId, boolean forUpdate);

    BigDecimal expenseUtilized(long accountId, long expenseId, Long excludeMovementId);

    /** Sum of the ACTIVE WITHDRAWALs that reference the LIABILITY_PAYMENT transfer as the payment of a card, excluding {@code excludeMovementId} (EF-11, additive). */
    BigDecimal cardPaymentReferenced(long accountId, long transferId, Long excludeMovementId);

    /** ACTIVE WITHDRAWALs of the fund that reference a card payment transfer (the card link of the fund cannot change while they exist). */
    long activeCardWithdrawals(long accountId, long fundId);

    // ------------------------------------------------------------------------------------------------ reads for warnings and coverage
    record ReferenceIssue(long fundId, long movementId, String kind, long recordId, String code, BigDecimal referenced, BigDecimal recordAmount) {
    }

    /** Existing references (ACTIVE movements) whose record is unavailable or whose accumulated amount exceeds the record. Pure read, never fixes anything. */
    List<ReferenceIssue> referenceIssues(long accountId, Collection<Long> fundIds);

    record CoverageLine(long fundId, String fundName, FundScope scope, Long owner, long movementId, BigDecimal amount, LocalDate date) {
    }

    List<CoverageLine> coverageOfExpense(long accountId, long expenseId);
}
