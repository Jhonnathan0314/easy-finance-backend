package com.easyfinance.financialflows;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.EventAgg;
import com.easyfinance.financialflows.application.service.FlowsMath;
import com.easyfinance.liquidity.domain.BalanceMath;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Classification arithmetic of EF-09 over classified events, without a database. */
class FlowsMathTest {

    private static final BigDecimal Z = BigDecimal.ZERO;

    private static BigDecimal n(long v) {
        return BigDecimal.valueOf(v);
    }

    private static EventAgg ev(String source, String component, String cls, String section, boolean monetary, String cap, long amount, long consumption, long cost, long liquidity, long card, long debt,
                               long receivable, long netWorth) {
        return new EventAgg(LocalDate.parse("2026-12-16"), source, component, cls, section, monetary, cap, n(amount), n(consumption), n(cost), n(liquidity), n(card), n(debt), n(receivable), n(netWorth));
    }

    @Test
    void withheldInterestIsInformativeAndNotSubtractedTwice() {
        List<EventAgg> rows = List.of(
                ev("INCOME", "NET", "OPERATING_INCOME", "OPERATING", true, "C", 1_000_000, 0, 0, 1_000_000, 0, 0, 0, 1_000_000),
                ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "C", 300_000, 300_000, 0, -300_000, 0, 0, 0, -300_000),
                ev("DEBT_PAYMENT", "INTEREST_WITHHELD", "FINANCIAL_COST", "NONE", false, "V", 20_000, 20_000, 20_000, 0, 0, 0, 0, 0),
                ev("DEBT_PAYMENT", "PRINCIPAL_WITHHELD", "NON_CASH_PRINCIPAL", "NONE", false, "V", 60_000, 0, 0, 0, 0, -60_000, 0, 60_000));
        var t = FlowsMath.totals(rows, true);
        assertThat(t.consumption().total()).isEqualByComparingTo("320000");
        assertThat(t.consumption().monetaryTotal()).isEqualByComparingTo("300000");
        assertThat(t.consumption().financialCost().withheld()).isEqualByComparingTo("20000");
        assertThat(t.economicResult()).isEqualByComparingTo("700000");
        assertThat(t.nonMonetary().withheldPrincipal()).isEqualByComparingTo("60000");
        assertThat(t.byFlows().total()).isEqualByComparingTo("760000");
        assertThat(t.netWorthColumn()).isEqualByComparingTo(t.byFlows().total());
        assertThat(t.cash().netLiquidityChange()).isEqualByComparingTo("700000");
    }

    @Test
    void loansLendingAndCollectionsAreCashButNotConsumptionNorIncome() {
        List<EventAgg> rows = List.of(
                ev("LOAN_DISBURSEMENT", "CAPITAL", "LOAN_PROCEEDS", "FINANCING", true, "C", 1_000_000, 0, 0, 1_000_000, 0, 1_000_000, 0, 0),
                ev("DEBT_PAYMENT", "CAPITAL", "PRINCIPAL_REPAYMENT", "FINANCING", true, "C", 200_000, 0, 0, -200_000, 0, -200_000, 0, 0),
                ev("DEBT_PAYMENT", "INTEREST", "FINANCIAL_COST", "FINANCING", true, "C", 30_000, 30_000, 30_000, -30_000, 0, 0, 0, -30_000),
                ev("RECEIVABLE_DISBURSEMENT", "CAPITAL", "LENDING", "LENDING", true, "C", 300_000, 0, 0, -300_000, 0, 0, 300_000, 0),
                ev("RECEIVABLE_COLLECTION", "CAPITAL", "LENDING_RECOVERY", "LENDING", true, "C", 100_000, 0, 0, 100_000, 0, 0, -100_000, 0),
                ev("RECEIVABLE_COLLECTION", "INTEREST", "FINANCIAL_INCOME", "FINANCIAL_INCOME", true, "C", 20_000, 0, 0, 20_000, 0, 0, 0, 20_000),
                ev("TRANSFER", "ASSET", "TRANSFER", "TRANSFER", true, "C", 50_000, 0, 0, 0, 0, 0, 0, 0));
        var t = FlowsMath.totals(rows, true);
        assertThat(t.consumption().total()).isEqualByComparingTo("30000");
        assertThat(t.income().operating()).isEqualByComparingTo("0");
        assertThat(t.income().financial()).isEqualByComparingTo("20000");
        assertThat(t.cash().financing().loanProceeds()).isEqualByComparingTo("1000000");
        assertThat(t.cash().financing().principalRepaid()).isEqualByComparingTo("200000");
        assertThat(t.cash().financing().interestPaid()).isEqualByComparingTo("30000");
        assertThat(t.cash().lending().disbursed()).isEqualByComparingTo("300000");
        assertThat(t.cash().lending().recovered()).isEqualByComparingTo("100000");
        assertThat(t.cash().financialIncome()).isEqualByComparingTo("20000");
        assertThat(t.cash().netLiquidityChange()).isEqualByComparingTo("590000");
        // the money identity: liquidity change = loans - principal - interest - lent + recovered + financial income
        assertThat(t.cash().netLiquidityChange()).isEqualByComparingTo(n(1_000_000 - 200_000 - 30_000 - 300_000 + 100_000 + 20_000));
    }

    @Test
    void eventsOutsideTheBalancesDoNotEnterCashButEnterConsumptionAndAreExplained() {
        List<EventAgg> rows = List.of(
                ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "V", 50_000, 50_000, 0, -50_000, 0, 0, 0, -50_000),
                ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "U", 7_000, 7_000, 0, -7_000, 0, 0, 0, -7_000));
        var t = FlowsMath.totals(rows, true);
        assertThat(t.consumption().total()).isEqualByComparingTo("57000");
        assertThat(t.cash().netLiquidityChange()).isEqualByComparingTo("-7000");
        var explanations = FlowsMath.explain(n(57_000), t);
        assertThat(explanations).extracting(e -> e.code()).containsExactly("UNASSIGNED_MOVEMENTS", "MOVEMENTS_NOT_COVERED_BY_BALANCES");
        assertThat(FlowsMath.totals(rows, false).cash()).isNull();
    }

    @Test
    void balanceMathRejectsUnknownSourceTypesAndKnowsTheNewOnes() {
        assertThatThrownBy(() -> BalanceMath.liquid(Z, Map.of("MYSTERY", n(1)))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> BalanceMath.card(Z, Map.of("MYSTERY", n(1)))).isInstanceOf(IllegalStateException.class);
        var b = BalanceMath.liquid(n(100), Map.of("LOAN_DISBURSEMENT", n(1000), "RECEIVABLE_DISBURSEMENT", n(-300), "RECEIVABLE_COLLECTION", n(120), "INCOME", n(10)));
        assertThat(b.computed()).isEqualByComparingTo("930");
        assertThat(b.loanProceeds()).isEqualByComparingTo("1000");
        assertThat(b.moneyLent()).isEqualByComparingTo("300");
        assertThat(b.collections()).isEqualByComparingTo("120");
        assertThat(b.inflows()).isEqualByComparingTo("10");
    }

    @Test
    void assetOverlayMovesConsumptionAndIncomeOutOfTheirClassesWithoutChangingTheFinancialNetWorthNorTheMoney() {
        // salary 1.000.000 (of which 700.000 was a sale of an asset, reclassified), an expense 300.000 of which 250.000 was capitalized as improvement
        List<EventAgg> rows = List.of(
                ev("INCOME", "OPERATING", "OPERATING_INCOME", "OPERATING", true, "C", 1_000_000, 0, 0, 1_000_000, 0, 0, 0, 1_000_000),
                ev("ASSET_DISPOSAL_INCOME", "RECLASSIFIED", "OPERATING_INCOME", "OPERATING", true, "C", -700_000, 0, 0, -700_000, 0, 0, 0, -700_000),
                ev("ASSET_DISPOSAL_INCOME", "PROCEEDS", "ASSET_DISPOSAL_PROCEEDS", "DISINVESTMENT", true, "C", 700_000, 0, 0, 700_000, 0, 0, 0, 700_000),
                ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "C", 300_000, 300_000, 0, -300_000, 0, 0, 0, -300_000),
                ev("ASSET_CAPITALIZATION", "CONSUMPTION_REVERSAL", "CONSUMPTION", "NONE", true, "V", -250_000, -250_000, 0, 0, 0, 0, 0, 250_000),
                ev("ASSET_CAPITALIZATION", "IMPROVEMENT", "ASSET_IMPROVEMENT", "NONE", false, "V", 250_000, 0, 0, 0, 0, 0, 0, -250_000));
        var t = FlowsMath.totals(rows, true);
        assertThat(t.income().operating()).isEqualByComparingTo("300000");                       // the sale is not operating income any more
        assertThat(t.consumption().total()).isEqualByComparingTo("50000");                       // the improvement is not consumption
        assertThat(t.byFlows().capitalizedInvestment()).isEqualByComparingTo("250000");
        assertThat(t.byFlows().assetDisposalProceeds()).isEqualByComparingTo("700000");
        // the financial net worth is what it was without the overlay: 1.000.000 - 300.000
        assertThat(t.byFlows().total()).isEqualByComparingTo("700000");
        assertThat(t.netWorthColumn()).isEqualByComparingTo(t.byFlows().total());
        assertThat(t.composition()).isEqualByComparingTo("0");
        // money: the reclassification of the proceeds is not an outflow, the inflows fall by it and the net liquidity is the same
        assertThat(t.cash().operating().inflows()).isEqualByComparingTo("300000");
        assertThat(t.cash().operating().outflows()).isEqualByComparingTo("300000");
        assertThat(t.cash().assetDisposalProceeds()).isEqualByComparingTo("700000");
        assertThat(t.cash().netLiquidityChange()).isEqualByComparingTo("700000");
        var bridge = FlowsMath.bridge(rows);
        assertThat(bridge).extracting(l -> l.code()).contains("ASSET_CAPITALIZED");
        assertThat(bridge.stream().filter(l -> l.code().equals("ASSET_CAPITALIZED")).findFirst().orElseThrow().amount()).isEqualByComparingTo("-250000");
        assertThat(bridge.get(bridge.size() - 1).amount()).isEqualByComparingTo(t.consumption().total());
    }

    @Test
    void withoutOverlayRowsTheNewFieldsAreZeroAndTheBridgeHasNoAssetLine() {
        List<EventAgg> rows = List.of(ev("INCOME", "OPERATING", "OPERATING_INCOME", "OPERATING", true, "C", 100, 0, 0, 100, 0, 0, 0, 100),
                ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "C", 40, 40, 0, -40, 0, 0, 0, -40));
        var t = FlowsMath.totals(rows, true);
        assertThat(t.byFlows().capitalizedInvestment()).isEqualByComparingTo("0");
        assertThat(t.byFlows().assetDisposalProceeds()).isEqualByComparingTo("0");
        assertThat(t.byFlows().total()).isEqualByComparingTo("60");
        assertThat(FlowsMath.bridge(rows)).extracting(l -> l.code()).doesNotContain("ASSET_CAPITALIZED");
    }

    @Test
    void doesNotClassifyAnOrdinaryBankExpenseAsPaidCardExpense() {
        var rows = List.of(ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "OPERATING", true, "C",
                100_000, 100_000, 0, -100_000, 0, 0, 0, -100_000));

        var explanations = FlowsMath.explain(Z, FlowsMath.totals(rows, true));

        assertThat(explanations).extracting(e -> e.code())
                .doesNotContain("PAID_CARD_EXPENSE_WITHOUT_OPERATIONAL_LIABILITY");
    }

    @Test
    void doesNotClassifyAnUnpaidCardExpenseAsPaidCardExpense() {
        var rows = List.of(ev("EXPENSE", "CONSUMPTION", "CONSUMPTION", "NONE", true, "C",
                100_000, 100_000, 0, 0, 100_000, 0, 0, -100_000));

        var explanations = FlowsMath.explain(Z, FlowsMath.totals(rows, true));

        assertThat(explanations).extracting(e -> e.code())
                .doesNotContain("PAID_CARD_EXPENSE_WITHOUT_OPERATIONAL_LIABILITY");
    }

    @Test
    void doesNotClassifyAnOrdinaryAssetTransferAsLegacyCardPayment() {
        var rows = List.of(ev("TRANSFER", "ASSET", "TRANSFER", "TRANSFER", true, "C",
                200_000, 0, 0, 0, 0, 0, 0, 0));

        var explanations = FlowsMath.explain(Z, FlowsMath.totals(rows, true));

        assertThat(explanations).extracting(e -> e.code())
                .doesNotContain("LEGACY_CARD_PAYMENT_WITHOUT_OPERATIONAL_LIABILITY");
    }
}
