package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * EF-09 end to end with the realistic EF-08 fixture plus: a loan received in cash (REST), a don Victor type debt (two NONE capital movements, untouched), money lent and collected,
 * and a retention (ALREADY_WITHHELD with interest). Proves: flows = balances identity, balance = ledger for every source type, completeness and the structural warnings.
 */
class FinancialFlowsIT extends LiquidityITSupport {

    private record Scenario(Fx fx, Ef08 e, long loanDebt, long victorDebt, long receivable) {
    }

    private Scenario scenario() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        // the SQL-seeded fixture payments do not move remaining_amount: make the debts consistent with their payments (what the application does)
        jdbc.update("UPDATE debt_payments SET capital_amount = 60000, interest_amount = 20000 WHERE id = ?", e.legacy().withheldPayment());
        jdbc.update("UPDATE debts SET remaining_amount = 400000 WHERE id = ?", e.legacy().installmentDebt());
        jdbc.update("UPDATE debts SET remaining_amount = 4540000 WHERE id = ?", e.legacy().manualDebt());
        // interest only debt (the loan received in cash)
        long loanDebt = interestOnlyDebt(a, p1, "Prestamo en caja", 100);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',100,NULL,'UNKNOWN','NONE','ACTIVE')", a, loanDebt);
        Reply loan = httpPost(fx.admin(), api(a) + "/debts/" + loanDebt + "/capital-movements", "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":1000000,\"movementDate\":\"2026-12-17\","
                + "\"datePrecision\":\"EXACT\",\"cashEffect\":\"CASH_INFLOW\",\"paymentMethodId\":" + e.legacy().pmDebit() + ",\"participantId\":" + p1 + ",\"idempotencyKey\":\"loan-" + System.nanoTime() + "\"}");
        assertThat(loan.status()).as(loan.body().toString()).isEqualTo(201);
        // don Victor: 30M undated + 20M approximate, no cash effect, untouched history
        long victor = interestOnlyDebt(a, p1, "Don Victor", 50_000_000);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',30000000,NULL,'UNKNOWN','NONE','ACTIVE')", a, victor);
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',20000000,DATE '2026-03-01','APPROXIMATE','NONE','ACTIVE')", a, victor);
        // money lent 300k (12-17, debit) and collected 100k capital + 20k interest (12-19, debit)
        long counterparty = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,?,?) RETURNING id", Long.class, a, "Juan", "juan");
        long receivable = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, disbursed_principal_registered, recovered_principal_registered, interest_collected_registered, principal_outstanding) "
                + "VALUES (?,?,?,'Prestamo a Juan','ACTIVE',300000,100000,20000,200000) RETURNING id", Long.class, a, counterparty, p1);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect, payment_method_id, participant_id) "
                + "VALUES (?,?,'DISBURSEMENT',300000,0,DATE '2026-12-17','EXACT','CASH_OUTFLOW',?,?)", a, receivable, e.legacy().pmDebit(), p1);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect, payment_method_id, participant_id) "
                + "VALUES (?,?,'COLLECTION',100000,20000,DATE '2026-12-19','EXACT','CASH_INFLOW',?,?)", a, receivable, e.legacy().pmDebit(), p1);
        return new Scenario(fx, e, loanDebt, victor, receivable);
    }

    private long interestOnlyDebt(long a, long p, String name, int total) {
        return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, p, name, total, total, total, d("2026-01-01"));
    }

    private JsonNode flows(Scenario s, String query) throws Exception {
        Reply r = httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-flows?" + query);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private List<String> codes(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get("code").asText()));
        return out;
    }

    @Test
    void flowsEqualBalancesWithLoansReceivablesAndRetentions() throws Exception {
        today("2026-12-20");
        Scenario s = scenario();
        JsonNode body = flows(s, "from=2026-12-15&to=2026-12-20");
        JsonNode t = body.get("total");
        assertThat(body.get("scope").asText()).isEqualTo("FINANCIAL");
        assertThat(body.get("totalNetWorth").isNull()).isTrue();
        assertThat(codes(body.get("structuralWarnings"))).contains("NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12", "CONSUMPTION_MAY_INCLUDE_ASSET_ACQUISITIONS_EF12");

        // retention: 20k interest withheld (informative, not subtracted twice), 60k principal falls without money
        assertThat(bd(t.get("consumption").get("financialCost").get("withheld"))).isEqualByComparingTo("20000");
        assertThat(bd(t.get("nonMonetary").get("withheldInterestCost"))).isEqualByComparingTo("20000");
        assertThat(bd(t.get("nonMonetary").get("withheldPrincipal"))).isEqualByComparingTo("60000");
        assertThat(bd(t.get("consumption").get("total")).subtract(bd(t.get("consumption").get("monetaryTotal")))).isEqualByComparingTo("20000");
        assertThat(bd(t.get("economicResult"))).isEqualByComparingTo(bd(t.get("income").get("total")).subtract(bd(t.get("consumption").get("monetaryTotal"))));
        JsonNode nw = t.get("financialNetWorthChange");
        assertThat(bd(nw.get("byFlows").get("total"))).isEqualByComparingTo(bd(t.get("economicResult")).add(new BigDecimal("60000")));
        // interest collected on money lent is financial income, never an income row
        assertThat(bd(t.get("income").get("financial"))).isEqualByComparingTo("20000");
        assertThat(bd(t.get("cash").get("financing").get("loanProceeds"))).isEqualByComparingTo("1000000");
        assertThat(bd(t.get("cash").get("lending").get("disbursed"))).isEqualByComparingTo("300000");
        assertThat(bd(t.get("cash").get("lending").get("recovered"))).isEqualByComparingTo("100000");

        // the identity: net worth by snapshots = by flows + explained differences (unassigned movements), nothing left unexplained
        assertThat(nw.get("bySnapshots").isNull()).isFalse();
        BigDecimal delta = bd(nw.get("bySnapshots").get("delta"));
        BigDecimal explained = BigDecimal.ZERO;
        for (JsonNode ex : nw.get("explanations")) {
            explained = explained.add(bd(ex.get("amount")));
        }
        assertThat(bd(nw.get("difference"))).isEqualByComparingTo(delta.subtract(bd(nw.get("byFlows").get("total"))));
        assertThat(bd(nw.get("unexplained"))).as(nw.toString()).isEqualByComparingTo("0");
        assertThat(delta).isEqualByComparingTo(bd(nw.get("byFlows").get("total")).add(explained));
        assertThat(codes(nw.get("explanations"))).contains("UNASSIGNED_MOVEMENTS", "PAID_CARD_EXPENSE_WITHOUT_OPERATIONAL_LIABILITY", "LEGACY_CARD_PAYMENT_WITHOUT_OPERATIONAL_LIABILITY");

        // the financial position agrees with the liquidity (same views and BalanceMath)
        Reply liq = liquidity(s.fx().admin(), s.fx().accountId(), "");
        Reply pos = httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-position");
        assertThat(pos.status()).isEqualTo(200);
        JsonNode c = pos.body().get("components");
        assertThat(bd(c.get("liquidity"))).isEqualByComparingTo(bd(liq.body().get("liquidTotal")));
        // Financial position is patrimonial: installment capital is already represented by debtsPrincipal.
        // The Cuentas Financieras liabilityTotal intentionally exposes the complete operational card debt.
        assertThat(bd(c.get("cardLiabilities"))).isEqualByComparingTo("0");
        assertThat(bd(c.get("receivablesPrincipal"))).isEqualByComparingTo("200000");
        assertThat(pos.body().get("totalNetWorth").isNull()).isTrue();
        assertThat(c.get("otherAssets").isNull()).isTrue();
        assertThat(bd(pos.body().get("financialNetPosition"))).isEqualByComparingTo(bd(c.get("liquidity")).add(bd(c.get("receivablesPrincipal"))).subtract(bd(c.get("debtsPrincipal"))).subtract(bd(c.get("cardLiabilities"))));
        assertThat(bd(c.get("debtsPrincipal"))).isEqualByComparingTo("55940100"); // 400k + 4.54M + (100 + 1M loan) + 50M don Victor
    }

    @Test
    void balanceEqualsLedgerForEverySourceTypeTheViewsReturn() throws Exception {
        today("2026-12-20");
        Scenario s = scenario();
        long a = s.fx().accountId();
        List<String> seen = new ArrayList<>();
        for (long fa : new long[]{s.e().bank(), s.e().cash(), s.e().card()}) {
            Reply ledger = httpGet(s.fx().admin(), api(a) + "/financial-accounts/" + fa + "/movements?size=200");
            assertThat(ledger.status()).as(ledger.body().toString()).isEqualTo(200);
            JsonNode rows = ledger.body().get("content");
            BigDecimal sum = bd(ledger.body().get("openingAmount"));
            for (JsonNode r : rows) {
                sum = sum.add(bd(r.get("signedAmount")));
                seen.add(r.get("sourceType").asText());
            }
            if (fa == s.e().card()) {
                // Card balances use the operational debt reader; opening-ledger rows are historical only.
                assertThat(sum).as("legacy card ledger").isNotEqualByComparingTo(balanceOf(s.fx().admin(), a, fa, null));
                continue;
            }
            assertThat(sum).as("ledger of " + fa).isEqualByComparingTo(balanceOf(s.fx().admin(), a, fa, null));
            if (rows.size() > 0) {
                assertThat(bd(rows.get(rows.size() - 1).get("runningBalance"))).isEqualByComparingTo(balanceOf(s.fx().admin(), a, fa, null));
            }
        }
        assertThat(seen).contains("LOAN_DISBURSEMENT", "RECEIVABLE_DISBURSEMENT", "RECEIVABLE_COLLECTION");
        // the view's source types are all known to BalanceMath (it fails loudly otherwise)
        for (String type : jdbc.queryForList("SELECT DISTINCT source_type FROM v_liquidity_movements", String.class)) {
            assertThat(com.easyfinance.liquidity.domain.BalanceMath.LIQUID_SOURCE_TYPES).contains(type);
        }
        for (String type : jdbc.queryForList("SELECT DISTINCT source_type FROM v_card_liability_movements", String.class)) {
            assertThat(com.easyfinance.liquidity.domain.BalanceMath.CARD_SOURCE_TYPES).contains(type);
        }
    }

    @Test
    void donVictorMovementsStayUntouchedAndDoNotDegradeCompleteness() throws Exception {
        today("2026-12-20");
        Scenario s = scenario();
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ? AND cash_effect = 'NONE'", Long.class, s.victorDebt());
        JsonNode body = flows(s, "from=2026-12-15&to=2026-12-20");
        assertThat(before).isEqualTo(2);
        // the liquidity of the bank never saw those 50M
        assertThat(balanceOf(s.fx().admin(), s.fx().accountId(), s.e().bank(), null)).isLessThan(new BigDecimal("10000000"));
        assertThat(codes(body.get("limitations"))).doesNotContain("UNDATED_FINANCING_MOVEMENTS", "ACCOUNT_NOT_INITIALIZED");
        assertThat(codes(body.get("dataWarnings"))).contains("HISTORICAL_MOVEMENTS_WITHOUT_CASH_EFFECT");
        // PARTIAL only because of the unassigned fixture movements
        assertThat(body.get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(codes(body.get("limitations"))).contains("UNASSIGNED_MOVEMENTS");
        // a loan WITHOUT cash effect and WITHOUT reason dated after the cutoff does degrade it
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',777000,DATE '2026-12-18','EXACT','NONE','ACTIVE')",
                s.fx().accountId(), s.victorDebt());
        JsonNode after = flows(s, "from=2026-12-15&to=2026-12-20");
        assertThat(codes(after.get("limitations"))).contains("UNDATED_FINANCING_MOVEMENTS");
        assertThat(after.get("limitations").toString()).contains("777000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Long.class, s.victorDebt())).isEqualTo(3);
    }

    @Test
    void completenessIsCompleteOnlyWhenNothingLimitsIt() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        // never COMPLETE with zero initialized accounts
        Reply none = httpGet(fx.admin(), api(a) + "/analytics/financial-position");
        assertThat(none.body().get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(codes(none.body().get("limitations"))).contains("ACCOUNT_NOT_INITIALIZED");
        assertThat(none.body().get("financialNetPosition").isNull()).isTrue();
        long bank = financialAccount(fx.admin(), a, "Solo " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(opening(fx.admin(), a, bank, "2026-12-14", "1000").status()).isEqualTo(200);
        Reply ok = httpGet(fx.admin(), api(a) + "/analytics/financial-position");
        assertThat(ok.body().get("completeness").asText()).isEqualTo("COMPLETE");
        assertThat(ok.body().get("limitations").size()).isZero();
        assertThat(bd(ok.body().get("financialNetPosition"))).isEqualByComparingTo("1000");
        Reply bal = httpGet(fx.admin(), api(a) + "/financial-accounts/" + bank + "/balance");
        assertThat(bal.body().get("completeness").asText()).isEqualTo("COMPLETE");
        // an ACTIVE account without opening degrades it
        financialAccount(fx.admin(), a, "SinApertura " + System.nanoTime(), "CASH", null);
        Reply partial = httpGet(fx.admin(), api(a) + "/analytics/financial-position");
        assertThat(partial.body().get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(codes(partial.body().get("limitations"))).containsExactly("ACCOUNT_NOT_INITIALIZED");
        // before the opening nothing is reconstructed
        Reply early = httpGet(fx.admin(), api(a) + "/analytics/financial-position?asOf=2026-12-01");
        assertThat(codes(early.body().get("limitations"))).contains("COVERAGE_BEFORE_OPENING");
    }

    @Test
    void eventsListIsPagedAndFiltered() throws Exception {
        today("2026-12-20");
        Scenario s = scenario();
        Reply r = httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-events?from=2026-12-15&to=2026-12-20&economicClass=LOAN_PROCEEDS&size=10");
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        assertThat(r.body().get("totalElements").asLong()).isEqualTo(1);
        assertThat(r.body().get("content").get(0).get("sourceType").asText()).isEqualTo("DEBT_CAPITAL_MOVEMENT");
        assertThat(httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-events?from=2026-12-15&to=2026-12-20&economicClass=NOPE").code()).isEqualTo("ECONOMIC_CLASS_INVALID");
        assertThat(httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-flows?from=2026-12-20&to=2026-12-15").code()).isEqualTo("FLOWS_RANGE_INVALID");
        assertThat(httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-flows?from=2026-12-15&to=2026-12-31").code()).isEqualTo("TO_IN_FUTURE");
        assertThat(httpGet(s.fx().admin(), api(s.fx().accountId()) + "/analytics/financial-position?asOf=2027-01-01").code()).isEqualTo("ASOF_IN_FUTURE");
    }

    @Test
    void securityAndIsolation() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        String base = api(fx.accountId()) + "/analytics/";
        for (String url : new String[]{"financial-flows?from=2026-12-01&to=2026-12-20", "financial-position", "financial-events?from=2026-12-01&to=2026-12-20"}) {
            assertThat(mvc.perform(get(base + url)).andReturn().getResponse().getStatus()).as(url).isEqualTo(401);
            assertThat(mvc.perform(get(base + url).header("Authorization", "Bearer " + forgedToken(fx.admin())).accept(MediaType.APPLICATION_JSON)).andReturn().getResponse().getStatus()).as(url).isEqualTo(401);
            assertThat(httpGet(fx.member(), base + url).status()).as(url).isEqualTo(200);
            assertThat(httpGet(fx.outsider(), base + url).status()).as(url).isIn(403, 404);
            // another account's id with this account's member: no access
            assertThat(httpGet(fx.admin(), api(fx.otherAccountId()) + "/analytics/" + url).status()).as(url).isIn(403, 404);
        }
    }

    @Test
    void periodGroupingSplitsTheRangeAndKeepsTheTotal() throws Exception {
        today("2026-12-20");
        Scenario s = scenario();
        JsonNode body = flows(s, "from=2026-12-15&to=2026-12-20&groupBy=PERIOD");
        assertThat(body.get("periods").size()).isEqualTo(1);
        assertThat(bd(body.get("periods").get(0).get("consumption").get("total"))).isEqualByComparingTo(bd(body.get("total").get("consumption").get("total")));
        assertThat(body.get("periodType").asText()).isEqualTo("CALENDAR_MONTH");
        JsonNode participant = flows(s, "from=2026-12-15&to=2026-12-20&participantId=" + s.fx().admin().participantId());
        assertThat(participant.get("total").get("financialNetWorthChange").get("bySnapshots").isNull()).isTrue();
    }
}
