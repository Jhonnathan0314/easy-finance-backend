package com.easyfinance.networth.application.response;

import com.easyfinance.financialflows.application.response.FlowViews.Explanation;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Read models of the TOTAL net worth (EF-12): financial position (EF-09, unchanged) + non-financial assets valued by declaration. Nothing is stored: every figure is composed from existing readers. */
public final class NetWorthViews {

    private NetWorthViews() {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DebtsPrincipal(BigDecimal linked, BigDecimal unlinked, BigDecimal total) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Components(BigDecimal liquidity, BigDecimal receivablesPrincipal, BigDecimal nonFinancialAssets, DebtsPrincipal debtsPrincipal, BigDecimal cardLiabilities, BigDecimal otherLiabilities,
                             String otherLiabilitiesBasis) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AssetLine(Long assetId, String name, String kind, String recognition, BigDecimal commercialValue, BigDecimal attributableValue, BigDecimal ownershipPercent,
                            BigDecimal improvementsSinceValuation, BigDecimal investmentNotYetValued, BigDecimal costBasis, BigDecimal linkedDebtRemaining, BigDecimal equity, LocalDate valuationDate,
                            boolean stale) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record OwnerValue(Long participantId, BigDecimal value) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Reconciliation(BigDecimal financialNetPosition, BigDecimal nonFinancialAssets, BigDecimal totalNetWorth, String formula) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record NetWorthView(Long accountId, LocalDate asOf, String scope, Components components, BigDecimal financialNetPosition, BigDecimal totalNetWorth, BigDecimal netWorthExcludingLiquidity,
                               BigDecimal fundsReservedWithinLiquidity, List<AssetLine> assets, List<OwnerValue> byOwner, Reconciliation reconciliationToFinancialPosition, String completeness,
                               List<Warning> limitations, List<Warning> structuralWarnings, List<Warning> dataWarnings) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialByFlows(BigDecimal operatingIncome, BigDecimal financialIncome, BigDecimal economicConsumption, BigDecimal capitalizedInvestment, BigDecimal nonMonetary,
                                   BigDecimal disposalProceedsReceived, BigDecimal total) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AssetsByValuation(BigDecimal recognition, BigDecimal revaluation, BigDecimal ownershipAdjustment, BigDecimal disposal, BigDecimal total) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BySnapshots(BigDecimal start, BigDecimal end, BigDecimal delta) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record NetWorthChangesView(Long accountId, LocalDate from, LocalDate to, FinancialByFlows financialByFlows, AssetsByValuation assetsByValuation, BigDecimal totalByFlows,
                                      BySnapshots bySnapshots, BigDecimal difference, List<Explanation> explanations, BigDecimal unexplained, String completeness, List<Warning> limitations) {
    }
}
