package com.easyfinance.assets.application.response;

import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Read models of EF-12 assets. Values are DECLARED (never computed by the application beyond the step rule x ownership percent); improvements never enter commercialValue / attributableValue. */
public final class AssetViews {

    private AssetViews() {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AcquisitionCost(BigDecimal amount, String basis) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CommercialValue(BigDecimal amount, Long valuationId, LocalDate valuationDate, String method, String basis, long ageMonths, boolean stale) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record LinkedDebt(Long debtId, String name, BigDecimal remainingAmount) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AssetView(Long id, Long accountId, String name, String kind, String scope, Long ownerParticipantId, LocalDate acquisitionDate, String acquisitionDatePrecision, BigDecimal declaredAcquisitionCost,
                            String state, String notes, long version, BigDecimal ownershipPercent, AcquisitionCost acquisitionCost, BigDecimal capitalizedImprovements, BigDecimal costBasis,
                            CommercialValue commercialValue, BigDecimal attributableValue, BigDecimal improvementsSinceValuation, BigDecimal investmentNotYetValued, LinkedDebt linkedDebt, BigDecimal equity,
                            String recognition, List<Warning> warnings) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AssetResult(AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record OwnershipView(Long id, Long assetId, LocalDate effectiveFrom, BigDecimal percent, String origin, Long disposalId, String reason, String status, String cancelReason, Long replacesVersionId, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record OwnershipResult(OwnershipView ownership, AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ValuationView(Long id, Long assetId, LocalDate valuationDate, BigDecimal amount, String method, String sourceNote, String status, String cancelReason, Long replacesValuationId, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ValuationResult(ValuationView valuation, AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DebtLinkView(Long id, Long assetId, Long debtId, BigDecimal allocationPercent, String status, String cancelReason, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancingExpense(Long id, String description, boolean technical, boolean reconciled, BigDecimal excessAmount) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancingPayment(Long paymentId, LocalDate paymentDate, String status, BigDecimal originalAmount, BigDecimal amount, BigDecimal capitalAmount,
                                   BigDecimal interestAmount, BigDecimal excessAmount, List<FinancingExpense> expenses, Long visibleExpenseId) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record LinkedDebtFinance(Long debtId, String name, String state, BigDecimal financedCapital, BigDecimal capitalAmortized,
                                    BigDecimal interestPaid, BigDecimal totalPaid, BigDecimal capitalPending, List<FinancingPayment> payments) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancingSummary(BigDecimal capitalFinanced, BigDecimal capitalAmortized, BigDecimal interestPaid, BigDecimal totalPaid,
                                   BigDecimal capitalPending, BigDecimal excessPaid, BigDecimal attributableValue, BigDecimal netWorth) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AssetFinancingView(Long assetId, FinancingSummary summary, List<LinkedDebtFinance> debts,
                                     boolean historicalDataComplete, List<String> historicalLimitations) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DebtLinkResult(DebtLinkView debtLink, AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DebtAllocationOption(Long debtId, String name, String state, BigDecimal financedCapital, BigDecimal remainingCapital,
                                       BigDecimal allocatedPercent, BigDecimal availablePercent, BigDecimal availableCapital) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CapitalizationView(Long id, Long assetId, String treatment, Long expenseId, BigDecimal amount, LocalDate capitalizationDate, String reason, String status, String cancelReason,
                                     Long replacesCapitalizationId, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CapitalizationResult(CapitalizationView capitalization, AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DisposalIncomeView(Long incomeId, BigDecimal amount) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DisposalView(Long id, Long assetId, LocalDate disposalDate, BigDecimal percentBefore, BigDecimal disposedPercent, Long valuationId, BigDecimal valuationAmount, BigDecimal carryingValue,
                               BigDecimal proceedsAmount, BigDecimal recoveryOfValue, BigDecimal gainLoss, String notes, List<DisposalIncomeView> incomes, String status, String cancelReason, Instant createdAt) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DisposalResult(DisposalView disposal, AssetView asset, boolean replayed) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CapitalizationCandidateView(Long expenseId, LocalDate expenseDate, String description, BigDecimal amount, BigDecimal effectiveAmount, BigDecimal unclassifiedAmount, boolean associated,
                                              Long categoryId, Long paymentMethodId, Long participantId, String expenseType) {
    }
}
