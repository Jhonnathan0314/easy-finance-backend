package com.easyfinance.cards.application.response;

import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Read models of the cards module (EF-11). Every figure says WHERE it comes from: {@code basis} = DECLARED (the user / the bank said it), CALCULATED (derived from registered movements) or
 * ESTIMATED (derived with an assumption: FIFO application of the payments, due dates from a rule). Calculated and declared figures are NEVER mixed or corrected against each other.
 * {@code paymentApplication} is always "ESTIMATED_FIFO". Interest and late interest are never calculated.
 */
public final class CardViews {

    public static final String BASIS_DECLARED = "DECLARED";
    public static final String BASIS_CALCULATED = "CALCULATED";
    public static final String BASIS_ESTIMATED = "ESTIMATED";

    private CardViews() {
    }

    /** A date with its origin: DECLARED | ESTIMATED | NOT_ESTIMABLE (date null). */
    public record DateValue(LocalDate date, String basis) {
    }

    /** An amount with its origin. amount null = not known / not computable. */
    public record AmountValue(BigDecimal amount, String basis) {
    }

    // ------------------------------------------------------------------------------------------------ terms
    public record TermsView(Long id, Long financialAccountId, LocalDate effectiveFrom, LocalDate effectiveTo, BigDecimal creditLimit, String cutRule, Integer cutDay, String dueRule, Integer dueDays,
                            Integer dueDay, BigDecimal eaRate, BigDecimal monthlyRate, BigDecimal defaultRate, String source, String note, String status, String basis, Instant createdAt, boolean replayed,
                            List<Warning> warnings) {
    }

    public record TermsListView(Long financialAccountId, LocalDate asOf, TermsView current, List<TermsView> versions, String basis) {
    }

    // ------------------------------------------------------------------------------------------------ opening composition
    public record OpeningCompositionView(Long id, Long financialAccountId, LocalDate asOfDate, BigDecimal declaredTotal, BigDecimal installmentCapital, List<Long> installmentDebtIds, String installmentHash,
                                         BigDecimal revolvingBalance, BigDecimal openingAmount, String status, BigDecimal difference, String note, String declaredBasis, String installmentCapitalBasis,
                                         BigDecimal currentInstallmentCapital, Instant createdAt, boolean replayed, List<Warning> warnings) {
    }

    // ------------------------------------------------------------------------------------------------ statements
    public record StatementView(Long id, Long financialAccountId, LocalDate periodStart, LocalDate cutDate, LocalDate dueDate, BigDecimal previousBalance, BigDecimal purchases, BigDecimal installments,
                                BigDecimal interest, BigDecimal fees, BigDecimal otherCharges, BigDecimal credits, BigDecimal payments, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment,
                                boolean minimumKnown, BigDecimal declaredCreditLimit, BigDecimal declaredUsed, BigDecimal declaredAvailable, String sourceRef, String status, Long replacesStatementId,
                                String cancelReason, String basis, Instant createdAt, boolean replayed, List<Warning> warnings) {
    }

    // ------------------------------------------------------------------------------------------------ movements
    public record MovementView(Long id, Long financialAccountId, String kind, String direction, String recordingMode, BigDecimal amount, LocalDate movementDate, Long expenseId, String reversedKind,
                               Long statementId, String description, String economicClass, String status, String cancelReason, Instant createdAt, boolean replayed, List<Warning> warnings) {
    }

    public record MovementPage(List<MovementView> content, int page, int size, long totalElements, int totalPages) {
    }

    // ------------------------------------------------------------------------------------------------ billing periods
    public record DeclaredSummary(Long statementId, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment, boolean minimumKnown) {
    }

    /**
     * previousUnpaid, charges, credits, paymentsInPeriod, totalDue (pago total facturado), paymentsApplied, pending (saldo pendiente) and cumulativePending are CALCULATED / ESTIMATED (basis); the minimum
     * payment is ONLY declared (null + minimumKnown=false when unknown). status OPEN | BILLED | PARTIALLY_PAID | PAID | OVERDUE; overdueKind only when OVERDUE (BELOW_MINIMUM | ABOVE_MINIMUM_BELOW_TOTAL |
     * MINIMUM_UNKNOWN): it never affirms a bank default and no interest is calculated.
     */
    public record BillingPeriodView(int index, LocalDate periodStart, DateValue cut, DateValue due, String status, String overdueKind, boolean minimumKnown, BigDecimal minimumPayment, String minimumBasis,
                                    BigDecimal previousUnpaid, BigDecimal charges, BigDecimal credits, BigDecimal paymentsInPeriod, BigDecimal totalDue, String totalDueBasis, BigDecimal paymentsApplied,
                                    BigDecimal pending, BigDecimal cumulativePending, String basis, String paymentApplication, DeclaredSummary declared, List<String> flags) {
    }

    public record CarryView(BigDecimal opening, BigDecimal paymentsApplied, BigDecimal remaining, String basis) {
    }

    public record BillingPeriodsView(Long financialAccountId, LocalDate asOf, CarryView openingCarry, List<BillingPeriodView> periods, String paymentApplication, String cardLiabilityBasis,
                                     String completeness, List<Warning> limitations, List<Warning> dataWarnings) {
    }

    // ------------------------------------------------------------------------------------------------ summary / overview / obligations
    public record LimitView(BigDecimal amount, String basis, Long termsId, LocalDate effectiveFrom) {
    }

    public record UsedComponents(BigDecimal revolvingLiability, BigDecimal installmentCapital, List<Long> installmentDebtIds) {
    }

    public record UsedView(BigDecimal amount, String basis, UsedComponents components) {
    }

    public record AvailableView(BigDecimal amount, String basis, boolean overLimit) {
    }

    public record DeclaredUsage(Long statementId, LocalDate cutDate, BigDecimal limit, BigDecimal used, BigDecimal available, String basis) {
    }

    public record ObligationView(Long financialAccountId, String cardName, boolean inactive, int periodIndex, Long statementId, DateValue cut, DateValue due, String status, String overdueKind,
                                 BigDecimal totalDue, String totalDueBasis, BigDecimal minimumPayment, boolean minimumKnown, String minimumBasis, BigDecimal pending, BigDecimal paymentsApplied,
                                 String paymentApplication) {
    }

    public record CardSummaryView(Long financialAccountId, String name, String status, boolean inactive, Long ownerParticipantId, LocalDate asOf, LimitView limit, UsedView used, AvailableView available,
                                  DeclaredUsage declared, DateValue nextCut, DateValue nextDue, AmountValue billed, AmountValue unbilled, AmountValue totalBalance, String periodStatus, String overdueKind,
                                  ObligationView nextObligation, String paymentApplication, String cardLiabilityBasis, String openingStatus, String completeness, List<Warning> limitations,
                                  List<Warning> dataWarnings) {
    }

    public record CardsOverviewView(LocalDate asOf, List<CardSummaryView> cards, BigDecimal totalLiability, BigDecimal totalUsed, String cardLiabilityBasis, String paymentApplication,
                                    List<Warning> dataWarnings) {
    }

    public record ObligationsView(LocalDate from, LocalDate to, LocalDate asOf, List<ObligationView> obligations, BigDecimal dueTotal, BigDecimal minimumTotal, boolean minimumKnownForAll, String basis,
                                  String paymentApplication, List<Warning> dataWarnings) {
    }

    // ------------------------------------------------------------------------------------------------ comparison / reconciliation
    /** declared vs calculated of one component; difference = declared - calculated (null when one side is unknown). */
    public record ComponentComparison(String component, BigDecimal declared, BigDecimal calculated, BigDecimal difference, String declaredBasis, String calculatedBasis) {
    }

    public record StatementComparisonView(Long statementId, Long financialAccountId, LocalDate periodStart, LocalDate cutDate, String statementStatus, List<ComponentComparison> components,
                                          BigDecimal totalDifference, String movementsHash, String completeness, boolean reconcilable, List<Warning> limitations, List<Warning> dataWarnings) {
    }

    public record CauseView(String component, String causeCode, BigDecimal explainedAmount, String note) {
    }

    public record ReconciliationView(Long id, Long financialAccountId, Long statementId, List<ComponentComparison> components, List<CauseView> causes, BigDecimal totalDifference, BigDecimal explainedAmount,
                                     BigDecimal unexplained, String status, String completeness, List<Warning> limitations, String note, boolean stale, String movementsHash, Instant createdAt, boolean replayed) {
    }
}
