package com.easyfinance.liquidity.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Read models of the liquidity module (EF-08, EF-09). completeness is COMPLETE only when no limitation applies; otherwise PARTIAL and limitations lists the concrete codes
 * (ACCOUNT_NOT_INITIALIZED, UNASSIGNED_MOVEMENTS, UNDATED_FINANCING_MOVEMENTS, UNRESOLVED_CASH_REFERENCE, COVERAGE_BEFORE_OPENING) with counts and amounts.
 * structuralWarnings no longer carries the EF-08 "pending EF-09" notice (loans, money lent and collections are integrated); it is kept (empty) for compatibility.
 * Data warnings (unassigned movements) stay separate.
 */
public final class LiquidityViews {

    private LiquidityViews() {
    }

    public record FinancialAccountView(Long id, Long accountId, String name, String kind, String accountClass, Long ownerParticipantId, String status,
                                       Instant createdAt, Instant updatedAt) {
    }

    public record OpeningBalanceView(Long id, Long financialAccountId, LocalDate balanceDate, BigDecimal amount, String note, String status, Instant createdAt,
                                     boolean replayed, boolean replacedPrevious) {
    }

    public record LinkView(Long id, Long financialAccountId, LocalDate effectiveFrom, LocalDate effectiveTo, String status, boolean backdated, Instant createdAt) {
    }

    /** change: CREATED | CHANGED | REMOVED | UNCHANGED. */
    public record PaymentMethodLinkView(Long paymentMethodId, String change, LinkView current, LinkView previous) {
    }

    public record Warning(String code, String message, Map<String, Object> details) {
    }

    /** Movements that no financial account owns (payment method without a link in force on the date, income without destination). Never imputed to an account. */
    public record UnassignedView(long count, BigDecimal amount, BigDecimal inflows, BigDecimal outflows) {
    }

    /** completeness is PARTIAL_EF09_PENDING while loans received / receivable cash effects are not integrated (structural); data problems go to dataWarnings. */
    public record BalanceView(Long financialAccountId, String name, String kind, String accountClass, LocalDate asOf, LocalDate balanceDate, BigDecimal openingAmount,
                              BigDecimal inflows, BigDecimal outflows, BigDecimal transfersIn, BigDecimal transfersOut, BigDecimal charges, BigDecimal payments,
                              BigDecimal computedBalance, String status, String completeness, List<Warning> structuralWarnings, List<Warning> dataWarnings,
                              UnassignedView unassigned, List<Warning> limitations, BigDecimal loanProceeds, BigDecimal moneyLent, BigDecimal collections,
                              String cardLiabilityBasis) {
    }

    public record LedgerEntry(LocalDate date, String sourceType, Long sourceId, String description, BigDecimal signedAmount, BigDecimal runningBalance, Long paymentMethodId) {
    }

    public record LedgerPage(Long financialAccountId, LocalDate balanceDate, BigDecimal openingAmount, List<LedgerEntry> content, int page, int size, long totalElements, int totalPages) {
    }

    public record AccountLine(Long financialAccountId, String name, String kind, Long ownerParticipantId, String status, LocalDate balanceDate, BigDecimal balance) {
    }

    public record OwnerTotal(Long ownerParticipantId, BigDecimal total) {
    }

    public record PeriodInfo(String periodType, LocalDate start, LocalDate end, boolean clamped) {
    }

    public record LiquidityView(LocalDate asOf, PeriodInfo period, String view, Long participantId, List<AccountLine> liquid, BigDecimal liquidTotal, List<OwnerTotal> byOwner,
                                List<AccountLine> household, BigDecimal householdTotal, List<AccountLine> cardLiabilities, BigDecimal liabilityTotal,
                                BigDecimal financialNetPosition, UnassignedView unassigned, UnassignedView unassignedCardCharges, String completeness,
                                List<Warning> structuralWarnings, List<Warning> dataWarnings, List<Warning> limitations, BigDecimal liquidNetPosition,
                                String cardLiabilityBasis) {
        /**
         * EF-08 compatibility. {@code financialNetPosition} here is ONLY liquidity minus card liabilities (same number as {@code liquidNetPosition}); it is NOT the
         * financial net worth of {@code /analytics/financial-position}, which also adds receivables and subtracts debts. Prefer {@code liquidNetPosition}.
         */
        @io.swagger.v3.oas.annotations.media.Schema(description = "DEPRECATED alias of liquidNetPosition (liquidity - card liabilities). NOT the financial net worth of /analytics/financial-position (that one adds receivables and subtracts debts).", deprecated = true)
        public BigDecimal financialNetPosition() {
            return financialNetPosition;
        }

        @io.swagger.v3.oas.annotations.media.Schema(description = "Liquid total minus card liabilities (liquidTotal - liabilityTotal). Reconciles with /analytics/financial-position through reconciliationToLiquidity.")
        public BigDecimal liquidNetPosition() {
            return liquidNetPosition;
        }
    }

    public record UnassignedMovement(LocalDate date, String domain, String sourceType, Long sourceId, String description, BigDecimal signedAmount, Long paymentMethodId) {
    }

    public record UnlinkedMethod(Long paymentMethodId, String name, String type) {
    }

    public record IncomesWithoutDestination(long count, BigDecimal amount) {
    }

    public record PossibleWithdrawal(Long expenseId, LocalDate date, BigDecimal amount, String description, Long paymentMethodId) {
    }

    public record DataQualityView(LocalDate asOf, LocalDate cutoffDate, String completeness, List<Warning> structuralWarnings, UnassignedView unassigned,
                                  List<UnassignedMovement> unassignedMovements, List<UnlinkedMethod> unlinkedPaymentMethods, IncomesWithoutDestination incomesWithoutDestination,
                                  List<PossibleWithdrawal> possibleWithdrawalsRegisteredAsExpense, List<Warning> limitations) {
    }

    public record TransferView(Long id, Long fromFinancialAccountId, Long toFinancialAccountId, BigDecimal amount, LocalDate transferDate, String transferKind,
                               String transferSubtype, String description, String status, String cancelReason, Instant createdAt, boolean replayed) {
    }

    public record PageView<T>(List<T> content, int page, int size, long totalElements, int totalPages) {
    }

    public record ReconciliationPreviewView(Long financialAccountId, LocalDate asOfDate, BigDecimal declaredBalance, BigDecimal computedBalance, BigDecimal difference,
                                            long unassignedCount, BigDecimal unassignedAmount, BigDecimal differenceAfterUnassigned, String status, String completeness,
                                            List<Warning> structuralWarnings, List<Warning> dataWarnings, String movementsHash, String planHash, List<Warning> limitations) {
    }

    public record ReconciliationView(Long id, Long financialAccountId, LocalDate asOfDate, BigDecimal declaredBalance, BigDecimal computedBalance, BigDecimal difference,
                                     long unassignedCount, BigDecimal unassignedAmount, BigDecimal differenceAfterUnassigned, String status, String causeCode, String note,
                                     String completeness, List<Warning> structuralWarnings, List<Warning> dataWarnings, boolean stale, Instant createdAt, boolean replayed,
                                     List<Warning> limitations) {
    }
}
