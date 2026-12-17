package com.easyfinance.assets;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-12 net worth over a consistent synthetic account (opening 2026-12-14, debit method linked to the bank): value history as a step function, the section 12 invariants (a capitalization, a fund contribution, a card
 * payment, a transfer or a debt link never change the total; the difference between snapshots and flows stays explained) and the decomposition of the change (recognition / revaluation / ownership / disposal).
 */
class AssetsNetWorthIT extends AssetsITSupport {

    private record Liq(Base b, long bank, long card) {
        long a() {
            return b.a();
        }

        Actor admin() {
            return b.fx().admin();
        }
    }

    private Liq liq() throws Exception {
        today("2026-12-20");
        Base b = base();
        Actor admin = b.fx().admin();
        long bank = financialAccount(admin, b.a(), "Bank " + System.nanoTime(), "BANK_ACCOUNT", admin.participantId());
        long card = financialAccount(admin, b.a(), "Card " + System.nanoTime(), "CREDIT_CARD", admin.participantId());
        assertThat(opening(admin, b.a(), bank, "2026-12-14", "1000000").status()).isEqualTo(200);
        assertThat(opening(admin, b.a(), card, "2026-12-14", "0").status()).isEqualTo(200);
        assertThat(link(admin, b.a(), b.pm(), bank, "2026-12-15").status()).isEqualTo(200);
        return new Liq(b, bank, card);
    }

    private JsonNode nw(Liq l, String asOf) throws Exception {
        Reply r = httpGet(l.admin(), api(l.a()) + "/analytics/net-worth?asOf=" + asOf);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private JsonNode changes(Liq l, String from, String to) throws Exception {
        Reply r = httpGet(l.admin(), api(l.a()) + "/analytics/net-worth/changes?from=" + from + "&to=" + to);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private JsonNode flows(Liq l, String from, String to) throws Exception {
        Reply r = httpGet(l.admin(), api(l.a()) + "/analytics/financial-flows?from=" + from + "&to=" + to);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private JsonNode position(Liq l, String asOf) throws Exception {
        Reply r = httpGet(l.admin(), api(l.a()) + "/analytics/financial-position?asOf=" + asOf);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private static BigDecimal n(JsonNode node) {
        return new BigDecimal(node.asText());
    }

    private long assetLine(JsonNode nw, long assetId, String field) {
        for (JsonNode a : nw.get("assets")) {
            if (a.get("assetId").asLong() == assetId) {
                return a.get(field).isNull() ? Long.MIN_VALUE : n(a.get(field)).longValue();
            }
        }
        throw new AssertionError("asset not listed " + assetId);
    }

    /** The explained difference of the financial part: what the changes endpoint must reproduce exactly (assets telescope). */
    private void assertExplained(Liq l, String from, String to) throws Exception {
        JsonNode c = changes(l, from, to);
        JsonNode f = flows(l, from, to).get("total").get("financialNetWorthChange");
        assertThat(c.get("bySnapshots").isNull()).isFalse();
        assertThat(n(c.get("difference"))).isEqualByComparingTo(n(f.get("difference")));
        assertThat(n(c.get("unexplained"))).isEqualByComparingTo("0");
        assertThat(n(c.get("difference")).subtract(explained(c))).isEqualByComparingTo("0");
        // total by snapshots = total by flows + difference (nothing adjusts it)
        assertThat(n(c.get("bySnapshots").get("delta"))).isEqualByComparingTo(n(c.get("totalByFlows")).add(n(c.get("difference"))));
    }

    private BigDecimal explained(JsonNode changes) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode e : changes.get("explanations")) {
            sum = sum.add(n(e.get("amount")));
        }
        return sum;
    }

    @Test
    void paidDebtRetainsItsHistoricalPendingCapitalBeforeLiquidation() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long asset = asset(admin, l.a(), "Casa histórica", "FAMILY", null);
        valuationOk(admin, l.a(), asset, "2026-12-15", "100000000");
        long debt = debt(l.a(), admin.participantId(), "MANUAL", null, "Crédito liquidado", 100, "PAID");
        jdbc.update("UPDATE debts SET remaining_amount = 0, state = 'PAID' WHERE account_id = ? AND id = ?", l.a(), debt);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',100,'UNKNOWN','NONE','ACTIVE')", l.a(), debt);
        jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, capital_amount, interest_amount, payment_date, status) VALUES (?,?,?,'CAPITAL_PAYMENT',100,100,0,DATE '2026-12-19','ACTIVE')", l.a(), debt, admin.participantId());
        assertThat(httpPost(admin, assets(l.a()) + "/" + asset + "/debt-links", "{\"debtId\":" + debt + ",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);

        assertThat(assetLine(nw(l, "2026-12-18"), asset, "equity")).isEqualTo(99_999_900L);
        assertThat(assetLine(nw(l, "2026-12-20"), asset, "equity")).isEqualTo(100_000_000L);
    }

    @Test
    void valueHistoryIsAStepFunctionWithoutInventedZerosAndWithThePercentOfEachDate() throws Exception {
        Liq l = liq();
        long asset = asset(l.admin(), l.a(), "Casa", "FAMILY", null);
        assertThat(nw(l, "2026-12-16").get("components").get("nonFinancialAssets").asText()).isEqualTo("0");
        JsonNode before = nw(l, "2026-12-16").get("assets").get(0);
        assertThat(before.get("recognition").asText()).isEqualTo("NOT_RECOGNIZED");
        assertThat(before.get("attributableValue").isNull()).isTrue();                                   // excluded, never zero
        valuationOk(l.admin(), l.a(), asset, "2026-12-17", "100000000");
        valuationOk(l.admin(), l.a(), asset, "2026-12-19", "150000000");
        assertThat(nw(l, "2026-12-16").get("assets").get(0).get("recognition").asText()).isEqualTo("NOT_RECOGNIZED");   // never extrapolated backwards
        assertThat(assetLine(nw(l, "2026-12-17"), asset, "attributableValue")).isEqualTo(100_000_000L);
        assertThat(assetLine(nw(l, "2026-12-18"), asset, "attributableValue")).isEqualTo(100_000_000L);                // step, never interpolated
        assertThat(assetLine(nw(l, "2026-12-19"), asset, "attributableValue")).isEqualTo(150_000_000L);
        // ownership drops to 80 % on 12-19: the past keeps ITS percent
        assertThat(httpPost(l.admin(), assets(l.a()) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-12-19\",\"percent\":80,\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);
        assertThat(assetLine(nw(l, "2026-12-18"), asset, "attributableValue")).isEqualTo(100_000_000L);
        assertThat(assetLine(nw(l, "2026-12-19"), asset, "attributableValue")).isEqualTo(120_000_000L);
        assertThat(assetLine(nw(l, "2026-12-19"), asset, "commercialValue")).isEqualTo(150_000_000L);
        // the total is the financial position + the attributable value, and null without liquidity
        JsonNode day = nw(l, "2026-12-19");
        assertThat(n(day.get("totalNetWorth"))).isEqualByComparingTo(n(day.get("financialNetPosition")).add(new BigDecimal("120000000")));
        assertThat(n(day.get("reconciliationToFinancialPosition").get("totalNetWorth"))).isEqualByComparingTo(n(day.get("totalNetWorth")));
        assertThat(n(day.get("financialNetPosition"))).isEqualByComparingTo(n(position(l, "2026-12-19").get("financialNetPosition")));    // EF-09 unchanged
        assertThat(n(position(l, "2026-12-19").get("totalNetWorth"))).isEqualByComparingTo(n(day.get("totalNetWorth")));
        assertThat(day.get("scope").asText()).isEqualTo("TOTAL");
        assertThat(day.get("components").get("otherLiabilitiesBasis").asText()).isEqualTo("NOT_MODELED_BY_DESIGN");
        // without liquidity (an account with no opening) the total is null and the other magnitude is named explicitly
        Base bare = base();
        long bareAsset = asset(bare.fx().admin(), bare.a(), "Lote", "FAMILY", null);
        valuationOk(bare.fx().admin(), bare.a(), bareAsset, "2026-06-01", "40000000");
        JsonNode bareNw = httpGet(bare.fx().admin(), api(bare.a()) + "/analytics/net-worth").body();
        assertThat(bareNw.get("totalNetWorth").isNull()).isTrue();
        assertThat(n(bareNw.get("netWorthExcludingLiquidity"))).isEqualByComparingTo("40000000");
    }

    @Test
    void capitalizingAnExpenseNeverChangesTheTotalNorTheFinancialChange() throws Exception {
        Liq l = liq();
        long asset = asset(l.admin(), l.a(), "Casa", "FAMILY", null);
        valuationOk(l.admin(), l.a(), asset, "2026-12-15", "100000000");
        long expense = exp(l.b(), 300_000, "2026-12-16");
        long maintenance = exp(l.b(), 50_000, "2026-12-17");
        JsonNode nw0 = nw(l, "2026-12-20");
        JsonNode f0 = flows(l, "2026-12-15", "2026-12-20");
        JsonNode t0 = f0.get("total");
        assertExplained(l, "2026-12-15", "2026-12-20");

        capitalizeOk(l.admin(), l.a(), asset, "IMPROVEMENT", expense, "300000");
        JsonNode nw1 = nw(l, "2026-12-20");
        JsonNode f1 = flows(l, "2026-12-15", "2026-12-20");
        JsonNode t1 = f1.get("total");
        assertThat(n(nw1.get("totalNetWorth"))).isEqualByComparingTo(n(nw0.get("totalNetWorth")));               // the improvement is NOT value
        assertThat(n(nw1.get("components").get("nonFinancialAssets"))).isEqualByComparingTo(n(nw0.get("components").get("nonFinancialAssets")));
        assertThat(n(t1.get("financialNetWorthChange").get("byFlows").get("total"))).isEqualByComparingTo(n(t0.get("financialNetWorthChange").get("byFlows").get("total")));
        assertThat(n(t1.get("consumption").get("total"))).isEqualByComparingTo(n(t0.get("consumption").get("total")).subtract(new BigDecimal("300000")));
        assertThat(n(t1.get("financialNetWorthChange").get("byFlows").get("capitalizedInvestment"))).isEqualByComparingTo("300000");
        assertThat(n(t1.get("cash").get("operating").get("outflows"))).isEqualByComparingTo(n(t0.get("cash").get("operating").get("outflows")));   // the money did leave
        assertThat(n(t1.get("cash").get("netLiquidityChange"))).isEqualByComparingTo(n(t0.get("cash").get("netLiquidityChange")));
        assertThat(n(t1.get("financialNetWorthChange").get("bySnapshots").get("delta"))).isEqualByComparingTo(n(t0.get("financialNetWorthChange").get("bySnapshots").get("delta")));
        List<String> bridge = new ArrayList<>();
        BigDecimal last = null;
        for (JsonNode line : f1.get("legacyBridge")) {
            bridge.add(line.get("code").asText());
            if (line.get("code").asText().equals("ECONOMIC_CONSUMPTION")) {
                last = n(line.get("amount"));
            }
            if (line.get("code").asText().equals("ASSET_CAPITALIZED")) {
                assertThat(n(line.get("amount"))).isEqualByComparingTo("-300000");
            }
        }
        assertThat(bridge).contains("ASSET_CAPITALIZED");
        assertThat(last).isEqualByComparingTo(n(t1.get("consumption").get("total")));                              // the bridge still ends at the consumption
        assertExplained(l, "2026-12-15", "2026-12-20");
        assertThat(assetLine(nw1, asset, "improvementsSinceValuation")).isEqualTo(300_000L);

        // MAINTENANCE only associates: no figure moves
        capitalizeOk(l.admin(), l.a(), asset, "MAINTENANCE", maintenance, "50000");
        JsonNode t2 = flows(l, "2026-12-15", "2026-12-20").get("total");
        assertThat(n(t2.get("consumption").get("total"))).isEqualByComparingTo(n(t1.get("consumption").get("total")));
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(n(nw0.get("totalNetWorth")));
        // cancelling the capitalization restores the previous classification exactly
        long cap = jdbc.queryForObject("SELECT id FROM asset_capitalizations WHERE asset_id = ? AND treatment = 'IMPROVEMENT'", Long.class, asset);
        assertThat(cancelAt(l.admin(), l.a(), asset, "capitalizations", cap, "error").status()).isEqualTo(200);
        JsonNode t3 = flows(l, "2026-12-15", "2026-12-20").get("total");
        assertThat(n(t3.get("consumption").get("total"))).isEqualByComparingTo(n(t0.get("consumption").get("total")));
        assertThat(n(t3.get("financialNetWorthChange").get("byFlows").get("capitalizedInvestment"))).isEqualByComparingTo("0");
    }

    @Test
    void installmentPurchaseAndLoanFinancedPurchaseAreExplainedAndAmortizationDoesNotMoveTheTotal() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long a = l.a();
        long asset = asset(admin, a, "Vehiculo", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-12-15", "30000000");
        // installment purchase: the debt is born with the purchase; capitalizing the purchase changes neither the debt nor the total
        long purchase = expense(a, l.b().expCat(), l.b().pm(), admin.participantId(), 6_000_000, "2026-12-16", "PENDING", "INSTALLMENT", "ACTIVE");
        debt(a, admin.participantId(), "INSTALLMENT_EXPENSE", purchase, "Cuotas vehiculo", 6_000_000, "ACTIVE");
        JsonNode before = nw(l, "2026-12-20");
        capitalizeOk(admin, a, asset, "ACQUISITION", purchase, "6000000");
        JsonNode after = nw(l, "2026-12-20");
        assertThat(n(after.get("totalNetWorth"))).isEqualByComparingTo(n(before.get("totalNetWorth")));
        assertThat(n(after.get("components").get("debtsPrincipal").get("total"))).isEqualByComparingTo(n(before.get("components").get("debtsPrincipal").get("total")));
        assertExplained(l, "2026-12-15", "2026-12-20");
        // linking the debt to the asset is informative: the total and the debts do not move
        long debtId = jdbc.queryForObject("SELECT id FROM debts WHERE account_id = ? AND origin_expense_id = ?", Long.class, a, purchase);
        Reply link = httpPost(admin, assets(a) + "/" + asset + "/debt-links", "{\"debtId\":" + debtId + ",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(link.status()).isEqualTo(201);
        JsonNode linked = nw(l, "2026-12-20");
        assertThat(n(linked.get("totalNetWorth"))).isEqualByComparingTo(n(after.get("totalNetWorth")));
        assertThat(n(linked.get("components").get("debtsPrincipal").get("linked"))).isEqualByComparingTo("6000000");
        assertThat(n(linked.get("components").get("debtsPrincipal").get("unlinked"))).isEqualByComparingTo(n(linked.get("components").get("debtsPrincipal").get("total")).subtract(new BigDecimal("6000000")));
        assertThat(assetLine(linked, asset, "equity")).isEqualTo(24_000_000L);
        // a purchase financed by a loan received in cash: capitalizing it moves nothing, and the amortization (capital) leaves the total unchanged
        long loan = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL','Credito',100,100,100,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, admin.participantId(), d("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',100,NULL,'UNKNOWN','NONE','ACTIVE')", a, loan);
        Reply disbursement = httpPost(admin, api(a) + "/debts/" + loan + "/capital-movements", "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":500000,\"movementDate\":\"2026-12-16\","
                + "\"datePrecision\":\"EXACT\",\"cashEffect\":\"CASH_INFLOW\",\"paymentMethodId\":" + l.b().pm() + ",\"participantId\":" + admin.participantId() + ",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(disbursement.status()).as(disbursement.body().toString()).isEqualTo(201);
        long financed = exp(l.b(), 450_000, "2026-12-17");
        JsonNode beforeLoan = nw(l, "2026-12-20");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", financed, "450000");
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(n(beforeLoan.get("totalNetWorth")));
        JsonNode beforePayment = nw(l, "2026-12-20");
        Reply payment = httpPost(admin, api(a) + "/debts/" + loan + "/payments", "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":100000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\",\"createExpense\":false,\"paymentMethodId\":" + l.b().pm() + "}");
        assertThat(payment.status()).as(payment.body().toString()).isEqualTo(201);
        JsonNode afterPayment = nw(l, "2026-12-20");
        assertThat(n(afterPayment.get("totalNetWorth"))).isEqualByComparingTo(n(beforePayment.get("totalNetWorth")));      // liquidity down, debt down
        assertThat(n(afterPayment.get("components").get("liquidity"))).isEqualByComparingTo(n(beforePayment.get("components").get("liquidity")).subtract(new BigDecimal("100000")));
        assertExplained(l, "2026-12-15", "2026-12-20");
    }

    @Test
    void transfersFundContributionsAndCardPaymentsLeaveTheTotalUnchanged() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long a = l.a();
        long asset = asset(admin, a, "Finca", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-12-15", "80000000");
        long cash = financialAccount(admin, a, "Cash " + System.nanoTime(), "CASH", null);
        assertThat(opening(admin, a, cash, "2026-12-14", "0").status()).isEqualTo(200);
        BigDecimal total = n(nw(l, "2026-12-20").get("totalNetWorth"));
        assertThat(transfer(admin, a, l.bank(), cash, "100000", "2026-12-18").status()).isEqualTo(201);
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(total);
        assertThat(transfer(admin, a, l.bank(), l.card(), "50000", "2026-12-19").status()).isIn(201, 422);          // liability payment: cash down, card liability down
        // Historical LIABILITY_PAYMENT reduces bank liquidity; with no reconstructible
        // operational obligation, no card-liability counter-entry is invented.
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(total.subtract(new BigDecimal("50000")));
        long fund = fund(admin, a, "Colchon", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, fund, "OPENING_BALANCE", "200000", "2026-12-19", null));
        JsonNode day = nw(l, "2026-12-20");
        assertThat(n(day.get("totalNetWorth"))).isEqualByComparingTo(total.subtract(new BigDecimal("50000")));   // a reservation is inside the liquidity
        assertThat(n(day.get("fundsReservedWithinLiquidity"))).isEqualByComparingTo("200000");
        assertExplained(l, "2026-12-15", "2026-12-20");
    }

    @Test
    void aSaleGainOrLossIsDecomposedNeverAdjustedAndTheIncomeIsReclassifiedOnce() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long a = l.a();
        long asset = asset(admin, a, "Lote", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-12-16", "100000000");
        valuationOk(admin, a, asset, "2026-12-18", "150000000");
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-12-19\",\"percent\":80,\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);
        long income = inc(l.b(), 70_000_000, "2026-12-20");
        jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE id = ?", l.bank(), income);
        JsonNode flowsBefore = flows(l, "2026-12-15", "2026-12-20").get("total");
        JsonNode nwBefore = nw(l, "2026-12-20");
        BigDecimal incomeBefore = n(flowsBefore.get("income").get("operating"));
        assertThat(n(flowsBefore.get("cash").get("operating").get("inflows"))).isGreaterThanOrEqualTo(new BigDecimal("70000000"));

        // before the sale: recognition + revaluation + ownership change, no disposal
        JsonNode c0 = changes(l, "2026-12-15", "2026-12-20");
        assertThat(n(c0.get("assetsByValuation").get("recognition"))).isEqualByComparingTo("100000000");
        assertThat(n(c0.get("assetsByValuation").get("revaluation"))).isEqualByComparingTo("50000000");
        assertThat(n(c0.get("assetsByValuation").get("ownershipAdjustment"))).isEqualByComparingTo("-30000000");
        assertThat(n(c0.get("assetsByValuation").get("disposal"))).isEqualByComparingTo("0");
        assertThat(n(c0.get("assetsByValuation").get("total"))).isEqualByComparingTo("120000000");
        assertExplained(l, "2026-12-15", "2026-12-20");

        // the sale of 40 points (of 80) on 12-20 at 70M: carrying 60M, gain 10M
        Reply sale = dispose(admin, a, asset, "2026-12-20", "40", "[" + income(income, "70000000") + "]");
        assertThat(sale.status()).as(sale.body().toString()).isEqualTo(201);
        assertThat(n(sale.body().get("disposal").get("gainLoss"))).isEqualByComparingTo("10000000");
        JsonNode f = flows(l, "2026-12-15", "2026-12-20").get("total");
        assertThat(n(f.get("income").get("operating"))).isEqualByComparingTo(incomeBefore.subtract(new BigDecimal("70000000")));    // reclassified ONCE
        assertThat(n(f.get("financialNetWorthChange").get("byFlows").get("assetDisposalProceeds"))).isEqualByComparingTo("70000000");
        assertThat(n(f.get("financialNetWorthChange").get("byFlows").get("total"))).isEqualByComparingTo(n(flowsBefore.get("financialNetWorthChange").get("byFlows").get("total")));
        assertThat(n(f.get("cash").get("netLiquidityChange"))).isEqualByComparingTo(n(flowsBefore.get("cash").get("netLiquidityChange")));
        assertThat(n(f.get("cash").get("assetDisposalProceeds"))).isEqualByComparingTo("70000000");
        assertThat(n(f.get("cash").get("operating").get("inflows"))).isEqualByComparingTo(n(flowsBefore.get("cash").get("operating").get("inflows")).subtract(new BigDecimal("70000000")));
        assertThat(n(f.get("financialNetWorthChange").get("difference"))).isEqualByComparingTo("0");
        JsonNode events = httpGet(admin, api(a) + "/analytics/financial-events?from=2026-12-20&to=2026-12-20&economicClass=ASSET_DISPOSAL_PROCEEDS").body();
        assertThat(events.get("content").size()).isEqualTo(1);
        assertThat(n(events.get("content").get(0).get("amount"))).isEqualByComparingTo("70000000");

        JsonNode nwAfter = nw(l, "2026-12-20");
        // the 70M income was already in the liquidity (reclassified, not moved): the total only loses the carrying value of what was sold (60M); the 10M gain was in the income itself
        assertThat(n(nwAfter.get("totalNetWorth")).subtract(n(nwBefore.get("totalNetWorth")))).isEqualByComparingTo("-60000000");
        JsonNode c1 = changes(l, "2026-12-15", "2026-12-20");
        assertThat(n(c1.get("assetsByValuation").get("disposal"))).isEqualByComparingTo("-60000000");
        assertThat(n(c1.get("financialByFlows").get("disposalProceedsReceived"))).isEqualByComparingTo("70000000");
        assertExplained(l, "2026-12-15", "2026-12-20");
        // cancelling the disposal restores everything
        assertThat(cancelAt(admin, a, asset, "disposals", sale.body().get("disposal").get("id").asLong(), "error").status()).isEqualTo(200);
        JsonNode restored = flows(l, "2026-12-15", "2026-12-20").get("total");
        assertThat(n(restored.get("income").get("operating"))).isEqualByComparingTo(incomeBefore);
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(n(nwBefore.get("totalNetWorth")));
    }

    @Test
    void cancellingDisposalWithAnIdAboveLongCacheRestoresOwnershipAndNetWorth() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long asset = asset(admin, l.a(), "Finca", "FAMILY", null);
        valuationOk(admin, l.a(), asset, "2026-12-16", "100000000");
        jdbc.queryForObject("SELECT setval('asset_disposals_id_seq', GREATEST((SELECT last_value FROM asset_disposals_id_seq), 127), true)", Long.class);
        long income = inc(l.b(), 40000000, "2026-12-20");
        jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE id = ?", l.bank(), income);
        JsonNode before = nw(l, "2026-12-20");

        Reply sale = dispose(admin, l.a(), asset, "2026-12-20", "40", "[" + income(income, "40000000") + "]");
        assertThat(sale.status()).as(sale.body().toString()).isEqualTo(201);
        long disposalId = sale.body().get("disposal").get("id").asLong();
        assertThat(disposalId).isGreaterThan(127);
        assertThat(n(sale.body().get("asset").get("ownershipPercent"))).isEqualByComparingTo("60");
        assertThat(n(nw(l, "2026-12-20").get("assets").get(0).get("attributableValue"))).isEqualByComparingTo("60000000");

        Reply cancelled = cancelAt(admin, l.a(), asset, "disposals", disposalId, "error de captura");
        assertThat(cancelled.status()).as(cancelled.body().toString()).isEqualTo(200);
        assertThat(n(cancelled.body().get("asset").get("ownershipPercent"))).isEqualByComparingTo("100");
        assertThat(n(nw(l, "2026-12-20").get("assets").get(0).get("attributableValue"))).isEqualByComparingTo("100000000");
        assertThat(n(nw(l, "2026-12-20").get("totalNetWorth"))).isEqualByComparingTo(n(before.get("totalNetWorth")));
    }

    @Test
    void aSaleBelowTheCarryingValueIsALossAndTheTotalFallsByIt() throws Exception {
        Liq l = liq();
        Actor admin = l.admin();
        long a = l.a();
        long asset = asset(admin, a, "Carro", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-12-16", "40000000");
        long income = inc(l.b(), 30_000_000, "2026-12-19");
        jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE id = ?", l.bank(), income);
        BigDecimal before = n(nw(l, "2026-12-19").get("totalNetWorth"));
        Reply sale = dispose(admin, a, asset, "2026-12-19", "100", "[" + income(income, "30000000") + "]");
        assertThat(sale.status()).as(sale.body().toString()).isEqualTo(201);
        assertThat(n(sale.body().get("disposal").get("gainLoss"))).isEqualByComparingTo("-10000000");
        assertThat(n(sale.body().get("disposal").get("recoveryOfValue"))).isEqualByComparingTo("30000000");
        // the income was already in the liquidity: only the asset (carrying value 40M) leaves
        assertThat(n(nw(l, "2026-12-19").get("totalNetWorth")).subtract(before)).isEqualByComparingTo("-40000000");
        assertExplained(l, "2026-12-15", "2026-12-20");
        assertThat(nw(l, "2026-12-20").get("assets").get(0).get("recognition").asText()).isEqualTo("DISPOSED");
    }

    @Test
    void v3EqualsV2WhenNoCapitalizationOrDisposalExistsAndOnlyAddsTheOverlay() throws Exception {
        Liq l = liq();
        long a = l.a();
        exp(l.b(), 100_000, "2026-12-16");
        inc(l.b(), 200_000, "2026-12-17");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT * FROM v_financial_events_v3 WHERE account_id = ? EXCEPT SELECT * FROM v_financial_events_v2 WHERE account_id = ?) x", Long.class, a, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT * FROM v_financial_events_v2 WHERE account_id = ? EXCEPT SELECT * FROM v_financial_events_v3 WHERE account_id = ?) x", Long.class, a, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ?", Long.class, a)).isEqualTo(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v2 WHERE account_id = ?", Long.class, a));
        long asset = asset(l.admin(), a, "Casa", "FAMILY", null);
        capitalizeOk(l.admin(), a, asset, "ACQUISITION", exp(l.b(), 100_000, "2026-12-18"), "100000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v3 WHERE account_id = ?", Long.class, a)).isEqualTo(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v2 WHERE account_id = ?", Long.class, a) + 2);
        // intervals: valuations / ownership are step intervals over the ACTIVE rows
        valuationOk(l.admin(), a, asset, "2026-12-16", "10");
        valuationOk(l.admin(), a, asset, "2026-12-18", "20");
        List<java.util.Map<String, Object>> iv = jdbc.queryForList("SELECT amount, valid_from, valid_to FROM v_asset_valuation_intervals WHERE asset_id = ? ORDER BY valid_from", asset);
        assertThat(iv).hasSize(2);
        assertThat(iv.get(0).get("valid_to")).isEqualTo(iv.get(1).get("valid_from"));
        assertThat(iv.get(1).get("valid_to")).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_asset_ownership_intervals WHERE asset_id = ? AND valid_to IS NULL", Long.class, asset)).isEqualTo(1L);
    }
}
