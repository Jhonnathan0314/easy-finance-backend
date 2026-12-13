package com.easyfinance.funds.application.response;

import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Read models of the funds module (EF-10). */
public final class FundViews {

    private FundViews() {
    }

    public record FundTarget(BigDecimal amount, LocalDate date, String datePrecision, BigDecimal expectedAmount, Integer recurrenceMonths) {
    }

    /**
     * Deterministic suggestion per cycle (never persisted, not a projection). status: NO_TARGET | NO_TARGET_DATE | FUNDED | OVERDUE | OK. perCycle is rounded UP to $1.000. With a month-precision
     * date, approximate=true and rangeMin..rangeMax is the range (perCycle = rangeMax, the conservative value). currentCycle* describe the current cycle used. By default the cycles are the account's operative ones (EF-07, with its transition): cycleSource ACCOUNT_CONFIG, periodType = type resolved for the current cycle
     * (CALENDAR_MONTH | FINANCIAL_CYCLE), cycleStartDay = start day in force, cycleTransition = the current cycle is a (shorter/longer) transition cycle. periodType / cycleStartDay request parameters override it (cycleSource OVERRIDE).
     */
    public record FundSuggestedContribution(String status, BigDecimal shortfall, BigDecimal perCycle, Integer remainingCycles, Integer remainingCyclesMax, boolean approximate, BigDecimal rangeMin,
                                        BigDecimal rangeMax, String periodType, String currentCycleLabel, LocalDate currentCycleStart, LocalDate currentCycleEnd, int cycleStartDay, String cycleSource, boolean cycleTransition) {
    }

    /** Informational only, never adjusts anything: fund balance vs the share of the held account that no other fund claims. difference > 0: the fund claims more than the account has. */
    public record FundReconciliation(BigDecimal accountBalance, BigDecimal expectedAccountShare, BigDecimal difference, String status, String note) {
    }

    public record FundHeld(Long financialAccountId, String name, String kind, Long ownerParticipantId, String accountStatus, FundReconciliation reconciliation) {
    }

    public record FundView(Long id, String name, String kind, String scope, Long ownerParticipantId, String state, String notes, long version, int renewalCount, Long heldFinancialAccountId,
                           FundTarget target, BigDecimal balance, BigDecimal declaredOpeningBalance, BigDecimal shortfall, BigDecimal coverage, boolean overFunded, FundSuggestedContribution suggestedContribution,
                           FundHeld held, List<Warning> dataWarnings, LocalDate balanceAsOf, Instant createdAt, Instant updatedAt, boolean replayed, Long cardFinancialAccountId, CardPaymentReserve cardPaymentReserve) {
    }

    public record FundMovementView(Long id, Long fundId, String movementType, BigDecimal amount, LocalDate movementDate, String fundingMode, Long transferId, Long expenseId, Long participantId,
                               String reason, String status, String cancelReason, Long replacesMovementId, Instant createdAt, Long cardPaymentTransferId) {
    }

    public record FundMovementResult(FundMovementView movement, FundView fund, boolean replayed) {
    }

    public record FundTargetHistoryView(Long id, String changeType, int sequenceNumber, FundTarget previousTarget, String previousState, FundTarget newTarget, BigDecimal balanceAtChange, String reason,
                                    Instant changedAt, Long changedBy) {
    }

    public record FundRenewalResult(FundView fund, FundTargetHistoryView renewal, boolean replayed) {
    }

    public record FundSummaryLine(Long fundId, String name, String kind, String scope, Long ownerParticipantId, BigDecimal balance, FundTarget target, BigDecimal shortfall, FundSuggestedContribution suggestedContribution) {
    }

    public record FundSummaryView(LocalDate asOf, String periodType, String currentCycleLabel, LocalDate currentCycleStart, LocalDate currentCycleEnd, List<FundSummaryLine> funds, BigDecimal totalPerCycle,
                              BigDecimal totalPerCycleMin, BigDecimal totalPerCycleMax, int fundsWithoutSuggestion, int cycleStartDay, String cycleSource, boolean cycleTransition) {
    }

    /** Informative (EF-11): obligations of the cards. NEVER subtracted from reserved / free. minimum null when not every obligation declares one. */
    public record CardObligationsView(BigDecimal dueTotal, BigDecimal minimum, String basis, DateValue dueDate, List<CardObligationLine> cards) {
    }

    public record DateValue(LocalDate date, String basis) {
    }

    public record CardObligationLine(Long cardFinancialAccountId, BigDecimal dueTotal, boolean minimumKnown, String overdueKind) {
    }

    /** Payment reserve of a fund linked to a card: suggested = max(due - balance of the funds linked to that card, 0). Informative, nothing is moved. */
    public record CardPaymentReserve(BigDecimal due, BigDecimal balance, BigDecimal suggested, String basis) {
    }

    public record FundAccountAvailability(Long financialAccountId, String name, String kind, Long ownerParticipantId, BigDecimal balance, BigDecimal reservedHeld, BigDecimal free, BigDecimal availableToSpend) {
    }

    /**
     * total / reserved / free of the liquidity. total = EF-08 liquidity (null and availability NOT_AVAILABLE when it cannot be computed). reserved = sum of the balances of the ACTIVE funds, each counted
     * ONCE, and is NOT available money. free = total - reserved with its REAL sign (can be negative: over-reserved, see dataWarnings OVER_RESERVED); availableToSpend = max(free, 0).
     * reserved = familyReserved + individualReserved (the funds the viewer may see) + individualReservedAggregate (individual funds of OTHER participants, no detail; null for administrators and individual views).
     */
    public record FundAvailabilityView(LocalDate asOf, String scope, Long participantId, String availability, BigDecimal total, BigDecimal reserved, String reservedLabel, BigDecimal free,
                                   BigDecimal availableToSpend, BigDecimal familyReserved, BigDecimal individualReserved, BigDecimal individualReservedAggregate, List<FundAccountAvailability> byAccount,
                                   String completeness, List<Warning> limitations, List<Warning> dataWarnings, CardObligationsView cardObligations, BigDecimal freeAfterCardDue) {
    }

    public record FundExpenseCoverageLine(Long fundId, String fundName, Long movementId, BigDecimal amount, LocalDate movementDate) {
    }

    /** covered = amount of the expense paid from fund reserves; the expense keeps its consumption, category and cash. hiddenCovered = covered by individual funds the caller cannot see (no detail). */
    public record FundExpenseCoverageView(Long expenseId, BigDecimal effectiveAmount, BigDecimal covered, BigDecimal uncovered, BigDecimal hiddenCovered, List<FundExpenseCoverageLine> funds, List<Warning> dataWarnings) {
    }

    /** An ASSET_TRANSFER that can back a TRANSFERRED contribution: referenced = sum of the ACTIVE TRANSFERRED contributions (of any fund) that already reference it; remaining = amount - referenced (> 0). */
    public record FundEligibleTransfer(Long transferId, LocalDate date, BigDecimal amount, BigDecimal referenced, BigDecimal remaining, Long fromFinancialAccountId, String fromFinancialAccountName, String description) {
    }

    /** replacingMovementId: when informed, that movement's own reference is excluded (the amounts a replacement could reuse). */
    public record FundEligibleCardPayment(Long transferId, LocalDate date, BigDecimal amount, BigDecimal referenced, BigDecimal remaining, Long fromFinancialAccountId, String fromFinancialAccountName, String description) {
    }

    public record FundEligibleCardPaymentsView(Long fundId, Long cardFinancialAccountId, Long replacingMovementId, List<FundEligibleCardPayment> payments) {
    }

    public record FundEligibleTransfersView(Long fundId, Long heldFinancialAccountId, Long replacingMovementId, List<FundEligibleTransfer> transfers) {
    }
}
