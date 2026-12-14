package com.easyfinance.financialflows.application.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.easyfinance.liquidity.application.response.LiquidityViews.Warning;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Read models of EF-09. The scope is ALWAYS the FINANCIAL net worth: totalNetWorth / otherAssets / otherLiabilities are null (extension point of EF-12) and the structural
 * warning NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12 says so. Structural warnings (what the model does not cover by design) and data warnings (what the data lacks) are separate;
 * limitations are the concrete reasons why completeness is PARTIAL.
 */
public final class FlowViews {

    private FlowViews() {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialCost(BigDecimal paid, BigDecimal withheld) {
    }

    /** nonFinancial + financialCost.paid + financialCost.withheld = total (economic consumption); monetaryTotal = total - withheld (money that actually left). */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Consumption(BigDecimal nonFinancial, FinancialCost financialCost, BigDecimal total, BigDecimal monetaryTotal) {
    }

    /** Income registered (already net of anything withheld before it arrived) + interest collected on money lent (financial income, never an income row). */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Income(BigDecimal operating, BigDecimal financial, BigDecimal total) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Operating(BigDecimal inflows, BigDecimal outflows) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Financing(BigDecimal loanProceeds, BigDecimal principalRepaid, BigDecimal interestPaid) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Lending(BigDecimal disbursed, BigDecimal recovered) {
    }

    /** Liquid-money flows from the cutoff (opening balances) on, only events with an exact date: netLiquidityChange = operating + financing + lending + financialIncome + transfersNet. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Cash(Operating operating, Financing financing, Lending lending, BigDecimal financialIncome, BigDecimal transfersNet, BigDecimal netLiquidityChange, BigDecimal cardLiabilityChange,
                       BigDecimal assetDisposalProceeds) {
    }

    /** No money moves: interest and principal withheld from the income before it arrived. The interest is informative (the registered income is already net of it). */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record NonMonetary(BigDecimal withheldInterestCost, BigDecimal withheldPrincipal) {
    }

    /**
     * incomes - monetary consumption + withheld principal - capitalizedInvestment + assetDisposalProceeds. The withheld interest cancels (implicit gross income and cost). EF-12 (additive): what was capitalized into
     * an asset stops being consumption (monetaryConsumption falls) but leaves the FINANCIAL net worth all the same (capitalizedInvestment); the sale proceeds stop being income (incomes fall) and come back as assetDisposalProceeds.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ByFlows(BigDecimal incomes, BigDecimal monetaryConsumption, BigDecimal withheldPrincipal, BigDecimal total, BigDecimal capitalizedInvestment, BigDecimal assetDisposalProceeds) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BySnapshots(BigDecimal start, BigDecimal end, BigDecimal delta) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Explanation(String code, BigDecimal amount, String message) {
    }

    /** difference = bySnapshots.delta - byFlows.total, decomposed in explanations; unexplained is what remains (e.g. remaining_amount of debts that does not match their payments). */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialNetWorthChange(ByFlows byFlows, BySnapshots bySnapshots, BigDecimal difference, List<Explanation> explanations, BigDecimal unexplained) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(name = "FinancialFlowPeriodInfo")
    public record PeriodInfo(String label, LocalDate start, LocalDate end) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PeriodFlows(PeriodInfo period, Consumption consumption, Income income, BigDecimal economicResult, Cash cash, NonMonetary nonMonetary, FinancialNetWorthChange financialNetWorthChange) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BridgeLine(String code, String label, BigDecimal amount) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Coverage(String consumption, String cash, LocalDate cashFrom, String netWorthBySnapshots, String debtsAndReceivablesBalance) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialFlowsView(Long accountId, LocalDate from, LocalDate to, String groupBy, String periodType, String scope, BigDecimal totalNetWorth, List<PeriodFlows> periods,
                                     PeriodFlows total, Coverage coverage, List<BridgeLine> legacyBridge, String completeness, List<Warning> limitations, List<Warning> structuralWarnings,
                                     List<Warning> dataWarnings) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PositionComponents(BigDecimal liquidity, BigDecimal receivablesPrincipal, BigDecimal debtsPrincipal, BigDecimal cardLiabilities, BigDecimal otherAssets, BigDecimal otherLiabilities) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PositionCoverage(String liquidity, LocalDate liquidityFrom, String debts, String receivables) {
    }

    /**
     * Numeric bridge between the two "net" figures: {@code liquidNetPosition} (= /liquidity {@code liquidNetPosition}, EF-08 "financialNetPosition": liquidity - card
     * liabilities) + receivablesPrincipal - debtsPrincipal = {@code financialNetPosition}. Null values when the liquidity cannot be computed.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ReconciliationToLiquidity(BigDecimal liquidity, BigDecimal cardLiabilities, BigDecimal liquidNetPosition, BigDecimal receivablesPrincipal,
                                            BigDecimal debtsPrincipal, BigDecimal financialNetPosition, String formula) {
    }

    /** financialNetPosition = liquidity + receivablesPrincipal - debtsPrincipal - cardLiabilities (null when no liquidity can be computed at all). */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialPositionView(Long accountId, LocalDate asOf, String scope, PositionComponents components, BigDecimal financialNetPosition, BigDecimal totalNetWorth,
                                        PositionCoverage coverage, String completeness, List<Warning> limitations, List<Warning> structuralWarnings, List<Warning> dataWarnings,
                                        ReconciliationToLiquidity reconciliationToLiquidity, String cardLiabilityBasis) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialEventView(String eventId, LocalDate date, String sourceType, Long sourceId, String component, String economicClass, String cashSection, boolean monetary,
                                     BigDecimal amount, BigDecimal consumptionAmount, BigDecimal financingCostAmount, BigDecimal liquidityDelta, BigDecimal cardLiabilityDelta,
                                     BigDecimal debtDelta, BigDecimal receivableDelta, BigDecimal financialNetWorthDelta, Long financialAccountId, Long paymentMethodId,
                                     Long participantId, String domain, String flags) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record FinancialEventsPage(List<FinancialEventView> content, int page, int size, long totalElements, int totalPages, Map<String, Long> countsByClass) {
    }
}
