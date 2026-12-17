package com.easyfinance.financialflows.application.service;

import com.easyfinance.financialflows.application.port.out.FinancialFlowsRepositoryPort.EventAgg;
import com.easyfinance.financialflows.application.response.FlowViews.BridgeLine;
import com.easyfinance.financialflows.application.response.FlowViews.ByFlows;
import com.easyfinance.financialflows.application.response.FlowViews.Cash;
import com.easyfinance.financialflows.application.response.FlowViews.Consumption;
import com.easyfinance.financialflows.application.response.FlowViews.Explanation;
import com.easyfinance.financialflows.application.response.FlowViews.Financing;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialCost;
import com.easyfinance.financialflows.application.response.FlowViews.Income;
import com.easyfinance.financialflows.application.response.FlowViews.Lending;
import com.easyfinance.financialflows.application.response.FlowViews.NonMonetary;
import com.easyfinance.financialflows.application.response.FlowViews.Operating;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Pure arithmetic of the EF-09 indicators over classified events (rows of v_financial_events grouped by day and component). Unit-tested without a database.
 * <ul>
 *   <li>consumption.total = non-financial consumption + financial cost paid + financial cost withheld (economic consumption); monetaryTotal excludes the withheld interest.</li>
 *   <li>economicResult (monetary) = incomes registered - monetary consumption. The withheld interest is NOT subtracted again: the registered income is already net of it.</li>
 *   <li>byFlows (financial net worth variation) = economicResult + withheld principal (the debt falls without money moving).</li>
 *   <li>cash: only events whose liquidity effect is covered by a balance (capture C) or unassigned after the cutoff (capture U).</li>
 * </ul>
 */
public final class FlowsMath {

    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private FlowsMath() {
    }

    public record Totals(Consumption consumption, Income income, BigDecimal economicResult, Cash cash, NonMonetary nonMonetary, ByFlows byFlows,
                         BigDecimal netWorthColumn, BigDecimal unassigned, BigDecimal uncovered, BigDecimal composition, BigDecimal unclassifiedCardCredits,
                         BigDecimal paidCardExpensesWithoutOperationalLiability, BigDecimal legacyCardPaymentsWithoutOperationalLiability) {
    }

    private static BigDecimal sum(List<EventAgg> rows, Predicate<EventAgg> filter, java.util.function.Function<EventAgg, BigDecimal> value) {
        BigDecimal total = ZERO;
        for (EventAgg r : rows) {
            if (filter.test(r)) {
                total = total.add(value.apply(r));
            }
        }
        return total;
    }

    private static boolean covered(EventAgg r) {
        return !"V".equals(r.capture());
    }

    public static Totals totals(List<EventAgg> rows, boolean cashAvailable) {
        BigDecimal consumptionTotal = sum(rows, r -> true, EventAgg::consumption);
        BigDecimal cost = sum(rows, r -> true, EventAgg::financingCost);
        BigDecimal withheld = sum(rows, r -> !r.monetary(), EventAgg::financingCost);
        BigDecimal paid = cost.subtract(withheld);
        Consumption consumption = new Consumption(consumptionTotal.subtract(cost), new FinancialCost(paid, withheld), consumptionTotal, consumptionTotal.subtract(withheld));
        BigDecimal operating = sum(rows, r -> "OPERATING_INCOME".equals(r.economicClass()), EventAgg::amount);
        BigDecimal financial = sum(rows, r -> "FINANCIAL_INCOME".equals(r.economicClass()), EventAgg::amount);
        Income income = new Income(operating, financial, operating.add(financial));
        BigDecimal economicResult = income.total().subtract(consumption.monetaryTotal());
        BigDecimal withheldPrincipal = sum(rows, r -> "NON_CASH_PRINCIPAL".equals(r.economicClass()), EventAgg::amount);
        NonMonetary nonMonetary = new NonMonetary(withheld, withheldPrincipal);
        // EF-12 overlay (v3): capitalized investment (an asset row, never consumption) and the sale proceeds that leave the operating income
        BigDecimal capitalized = sum(rows, r -> "ASSET_ACQUISITION".equals(r.economicClass()) || "ASSET_IMPROVEMENT".equals(r.economicClass()), EventAgg::amount);
        BigDecimal disposalProceeds = sum(rows, r -> "ASSET_DISPOSAL_PROCEEDS".equals(r.economicClass()), EventAgg::amount);
        ByFlows byFlows = new ByFlows(income.total(), consumption.monetaryTotal(), withheldPrincipal,
                economicResult.add(withheldPrincipal).subtract(capitalized).add(disposalProceeds), capitalized, disposalProceeds);

        Cash cash = null;
        if (cashAvailable) {
            Predicate<EventAgg> cov = FlowsMath::covered;
            // the reclassification of sale proceeds (OPERATING_INCOME with negative liquidity) lowers the inflows instead of counting as an outflow
            BigDecimal inflows = sum(rows, r -> cov.test(r) && "OPERATING".equals(r.cashSection()) && (r.liquidity().signum() > 0 || ("OPERATING_INCOME".equals(r.economicClass()) && r.liquidity().signum() < 0)), EventAgg::liquidity);
            BigDecimal outflows = sum(rows, r -> cov.test(r) && "OPERATING".equals(r.cashSection()) && r.liquidity().signum() < 0 && !"OPERATING_INCOME".equals(r.economicClass()), EventAgg::liquidity).negate();
            BigDecimal assetProceeds = sum(rows, r -> cov.test(r) && "ASSET_DISPOSAL_PROCEEDS".equals(r.economicClass()), EventAgg::liquidity);
            BigDecimal loans = sum(rows, r -> cov.test(r) && "LOAN_PROCEEDS".equals(r.economicClass()), EventAgg::liquidity);
            BigDecimal principal = sum(rows, r -> cov.test(r) && "PRINCIPAL_REPAYMENT".equals(r.economicClass()), EventAgg::liquidity).negate();
            BigDecimal interest = sum(rows, r -> cov.test(r) && "FINANCIAL_COST".equals(r.economicClass()), EventAgg::liquidity).negate();
            BigDecimal disbursed = sum(rows, r -> cov.test(r) && "LENDING".equals(r.economicClass()), EventAgg::liquidity).negate();
            BigDecimal recovered = sum(rows, r -> cov.test(r) && "LENDING_RECOVERY".equals(r.economicClass()), EventAgg::liquidity);
            BigDecimal financialIncome = sum(rows, r -> cov.test(r) && "FINANCIAL_INCOME".equals(r.economicClass()), EventAgg::liquidity);
            BigDecimal transfers = sum(rows, r -> cov.test(r) && "TRANSFER".equals(r.economicClass()), EventAgg::liquidity);
            BigDecimal net = sum(rows, cov, EventAgg::liquidity);
            BigDecimal cards = sum(rows, cov, EventAgg::card);
            cash = new Cash(new Operating(inflows, outflows), new Financing(loans, principal, interest), new Lending(disbursed, recovered), financialIncome, transfers, net, cards, assetProceeds);
        }
        BigDecimal unassigned = sum(rows, r -> "U".equals(r.capture()), r -> r.liquidity().subtract(r.card()));
        BigDecimal uncovered = sum(rows, r -> "V".equals(r.capture()), r -> r.liquidity().subtract(r.card()));
        BigDecimal composition = sum(rows, r -> true, r -> r.liquidity().subtract(r.card()).add(r.receivable()).subtract(r.debt()).subtract(r.netWorth()));
        BigDecimal paidCardExpensesWithoutOperationalLiability = sum(rows,
                r -> "EXPENSE".equals(r.sourceType()) && "CONSUMPTION".equals(r.component()) && "OPERATING".equals(r.cashSection()) && r.card().signum() > 0,
                r -> r.amount().add(r.liquidity()));
        BigDecimal legacyCardPaymentsWithoutOperationalLiability = sum(rows,
                r -> "TRANSFER".equals(r.sourceType()) && "CARD_LEG".equals(r.component()),
                r -> r.amount().negate());
        return new Totals(consumption, income, economicResult, cash, nonMonetary, byFlows, sum(rows, r -> true, EventAgg::netWorth), unassigned, uncovered, composition,
                sum(rows, r -> "CARD_MOVEMENT".equals(r.sourceType()) && "OTHER_CREDIT".equals(r.component()) && "C".equals(r.capture()), r -> r.card().negate()),
                paidCardExpensesWithoutOperationalLiability, legacyCardPaymentsWithoutOperationalLiability);
    }

    /**
     * difference = snapshots - flows = composition - unassigned - uncovered + drift, where composition is the net effect of movements that change the debts / receivables
     * without money (a debt increase without cash...), unassigned / uncovered the liquidity changes the balances do not contain, and drift (unexplained) the rest.
     */
    public static List<Explanation> explain(BigDecimal difference, Totals t) {
        List<Explanation> out = new ArrayList<>();
        if (t.unassigned().signum() != 0) {
            out.add(new Explanation("UNASSIGNED_MOVEMENTS", t.unassigned().negate(), "Movements without a financial account are in the flows but in no balance."));
        }
        if (t.uncovered().signum() != 0) {
            out.add(new Explanation("MOVEMENTS_NOT_COVERED_BY_BALANCES", t.uncovered().negate(), "Movements dated before the opening of their account, or of an account without opening balance."));
        }
        if (t.unclassifiedCardCredits().signum() != 0) {
            out.add(new Explanation("UNCLASSIFIED_CARD_CREDITS", t.unclassifiedCardCredits(), "Card credits without a classification (OTHER_CREDIT) lower the card liability without being income or consumption."));
        }
        if (t.paidCardExpensesWithoutOperationalLiability().signum() != 0) {
            out.add(new Explanation("PAID_CARD_EXPENSE_WITHOUT_OPERATIONAL_LIABILITY", t.paidCardExpensesWithoutOperationalLiability(), "A paid card expense has historical consumption, but no reconstructible operational liability at the snapshot date."));
        }
        if (t.legacyCardPaymentsWithoutOperationalLiability().signum() != 0) {
            out.add(new Explanation("LEGACY_CARD_PAYMENT_WITHOUT_OPERATIONAL_LIABILITY", t.legacyCardPaymentsWithoutOperationalLiability(), "A historical LIABILITY_PAYMENT reduced liquidity, but no operational card obligation can be reconstructed without reinterpreting the historical record."));
        }
        if (t.composition().signum() != 0) {
            out.add(new Explanation("NON_CASH_MOVEMENTS", t.composition(), "Loans or amounts lent registered without cash effect change the debts / receivables without money."));
        }
        return out;
    }

    public static BigDecimal unexplained(BigDecimal difference, List<Explanation> explanations) {
        BigDecimal explained = ZERO;
        for (Explanation e : explanations) {
            explained = explained.add(e.amount());
        }
        return difference.subtract(explained);
    }

    /** Legacy cash outflow (cashflow: simple PAID expenses net of EF-03 + debt payments in cash) -> economic consumption. */
    public static List<BridgeLine> bridge(List<EventAgg> rows) {
        BigDecimal legacyOutflow = sum(rows, r -> ("EXPENSE".equals(r.sourceType()) || "DEBT_PAYMENT".equals(r.sourceType())) && r.monetary() && !"NONE".equals(r.cashSection())
                && List.of("CONSUMPTION", "LENDING", "PRINCIPAL_REPAYMENT", "FINANCIAL_COST").contains(r.economicClass()), EventAgg::amount);
        BigDecimal unpaid = sum(rows, r -> "EXPENSE".equals(r.sourceType()) && "NONE".equals(r.cashSection())
                && (("CONSUMPTION".equals(r.component()) && "CONSUMPTION".equals(r.economicClass())) || ("RECLASSIFIED".equals(r.component()) && "FINANCIAL_COST".equals(r.economicClass()))), EventAgg::amount);
        // EF-11: card movements (interest, fees, insurance, taxes: +; refunds and reversals: -, on the date of the movement) are consumption that no expense / debt payment carries
        BigDecimal cardMovements = sum(rows, r -> "CARD_MOVEMENT".equals(r.sourceType()) && r.monetary(), EventAgg::consumption);
        BigDecimal purchases = sum(rows, r -> "EXPENSE".equals(r.sourceType()) && "PURCHASE".equals(r.component()), EventAgg::amount);
        BigDecimal principal = sum(rows, r -> "PRINCIPAL_REPAYMENT".equals(r.economicClass()), EventAgg::amount);
        BigDecimal lent = sum(rows, r -> "EXPENSE".equals(r.sourceType()) && "LENDING".equals(r.economicClass()) && !"NONE".equals(r.cashSection()), EventAgg::amount);
        BigDecimal withheld = sum(rows, r -> !r.monetary() && "FINANCIAL_COST".equals(r.economicClass()), EventAgg::consumption);
        BigDecimal capitalized = sum(rows, r -> "ASSET_ACQUISITION".equals(r.economicClass()) || "ASSET_IMPROVEMENT".equals(r.economicClass()), EventAgg::amount);
        BigDecimal total = legacyOutflow.add(unpaid).add(purchases).subtract(principal).subtract(lent).add(withheld).add(cardMovements).subtract(capitalized);
        List<BridgeLine> lines = new ArrayList<>();
        lines.add(new BridgeLine("LEGACY_CASH_OUTFLOW", "Caja legada: gastos simples pagados (neto EF-03) + pagos de deuda en efectivo", legacyOutflow));
        lines.add(new BridgeLine("UNPAID_SIMPLE_EXPENSES", "+ gastos simples no pagados aun (consumo sin caja)", unpaid));
        lines.add(new BridgeLine("INSTALLMENT_PURCHASES", "+ compras a cuotas completas en la fecha de compra (la caja las ve cuota a cuota)", purchases));
        lines.add(new BridgeLine("PRINCIPAL_REPAYMENTS", "- capital de deudas pagado (amortizacion: pasivo, no consumo; incluye el gasto generado de cada cuota)", principal.negate()));
        lines.add(new BridgeLine("MONEY_LENT_AS_EXPENSE", "- gastos que son dinero prestado (referencia verificada a un movimiento por cobrar)", lent.negate()));
        lines.add(new BridgeLine("WITHHELD_INTEREST", "+ interes retenido antes de recibir el ingreso (costo financiero sin caja)", withheld));
        if (cardMovements.signum() != 0) {
            lines.add(new BridgeLine("CARD_MOVEMENTS", "+ cargos y creditos de tarjeta no registrados como gasto (intereses, comisiones, seguros, impuestos; devoluciones restan en su fecha)", cardMovements));
        }
        if (capitalized.signum() != 0) {
            lines.add(new BridgeLine("ASSET_CAPITALIZED", "- gastos capitalizados en un activo (adquisicion o mejora: inversion, no consumo)", capitalized.negate()));
        }
        lines.add(new BridgeLine("ECONOMIC_CONSUMPTION", "= consumo economico", total));
        return lines;
    }
}
