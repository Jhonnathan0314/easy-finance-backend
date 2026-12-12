package com.easyfinance.funds;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-10 end to end over the realistic EF-08 fixture: reserves are derived, never move money, never change consumption / cash / liquidity, and the availability keeps total = reserved + free. */
class FundsFlowIT extends FundsITSupport {

    private long events(long a) {
        return rows("v_financial_events", a);
    }

    private long liquidityRows(long a) {
        return rows("v_liquidity_movements", a);
    }

    private JsonNode warning(JsonNode view, String code) {
        for (JsonNode w : view.get("dataWarnings")) {
            if (w.get("code").asText().equals(code)) {
                return w;
            }
        }
        return null;
    }

    @Test
    void fullFlowOverTheRealisticFixture() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        Actor member = fx.member();
        var analyticsBefore = analyticsSnapshot(admin, a);
        BigDecimal liquidBefore = bd(liquidity(admin, a, null).body().get("liquidTotal"));
        long eventsBefore = events(a);
        long liquidityBefore = liquidityRows(a);
        long transfersBefore = rows("account_transfers", a);
        long expensesBefore = rows("expenses", a);
        long incomesBefore = rows("incomes", a);

        // family recurring fund (SOAT): expected 600.000 every 12 months, next due 2027-05-17; declared opening + one virtual contribution
        long soat = fund(admin, a, "SOAT", "RECURRING", "FAMILY", ",\"expectedAmount\":600000,\"recurrenceMonths\":12,\"targetDate\":\"2027-05-17\"");
        ok(mv(admin, a, soat, "OPENING_BALANCE", "100000", "2026-12-01", null));
        ok(mv(admin, a, soat, "CONTRIBUTION", "50000", "2026-12-18", null));
        JsonNode soatView = httpGet(admin, funds(a) + "/" + soat).body();
        assertThat(bd(soatView.get("balance"))).isEqualByComparingTo("150000");
        assertThat(bd(soatView.get("declaredOpeningBalance"))).isEqualByComparingTo("100000");
        assertThat(bd(soatView.get("shortfall"))).isEqualByComparingTo("450000");
        assertThat(bd(soatView.get("coverage"))).isEqualByComparingTo("0.25");
        JsonNode suggestion = soatView.get("suggestedContribution");
        assertThat(suggestion.get("status").asText()).isEqualTo("OK");
        assertThat(suggestion.get("remainingCycles").asInt()).isEqualTo(6);              // 2026-12 .. 2027-05
        assertThat(bd(suggestion.get("perCycle"))).isEqualByComparingTo("75000");
        // member's individual fund (approximate month date -> range) and the admin's own individual fund
        long trip = fund(member, a, "Viaje", "FUTURE_EXPENSE", "INDIVIDUAL", ",\"targetAmount\":2000000,\"targetDate\":\"2027-06-20\",\"targetDatePrecision\":\"MONTH\"");
        ok(mv(member, a, trip, "CONTRIBUTION", "200000", "2026-12-19", null));
        assertThat(httpGet(member, funds(a) + "/" + trip).body().get("suggestedContribution").get("approximate").asBoolean()).isTrue();
        long contingency = fund(admin, a, "Imprevistos", "CONTINGENCY", "INDIVIDUAL", ",\"targetAmount\":1000000");
        ok(mv(admin, a, contingency, "OPENING_BALANCE", "300000", "2026-12-10", null));

        // availability: total is the EF-08 liquidity, reserved counts each fund once, free keeps total = reserved + free, completeness is inherited unchanged
        Reply av = availability(admin, a, null);
        assertThat(av.status()).isEqualTo(200);
        JsonNode v = av.body();
        assertThat(v.get("availability").asText()).isEqualTo("AVAILABLE");
        assertThat(bd(v.get("total"))).isEqualByComparingTo(liquidBefore);
        assertThat(bd(v.get("reserved"))).isEqualByComparingTo("650000");
        assertThat(bd(v.get("free"))).isEqualByComparingTo(liquidBefore.subtract(new BigDecimal("650000")));
        assertThat(bd(v.get("reserved")).add(bd(v.get("free")))).isEqualByComparingTo(bd(v.get("total")));
        assertThat(bd(v.get("availableToSpend"))).isEqualByComparingTo(bd(v.get("free")));
        assertThat(v.get("reservedLabel").asText()).contains("no es dinero disponible");
        assertThat(v.get("completeness").asText()).isEqualTo(liquidity(admin, a, null).body().get("completeness").asText());
        assertThat(v.path("individualReservedAggregate").isMissingNode() || v.path("individualReservedAggregate").isNull()).as("individualReservedAggregate is omitted when null").isTrue();
        // the member sees the SAME reserved total, its own individual fund in detail and the admin's as an aggregate without identification
        JsonNode mv = availability(member, a, null).body();
        assertThat(bd(mv.get("reserved"))).isEqualByComparingTo("650000");
        assertThat(bd(mv.get("familyReserved"))).isEqualByComparingTo("150000");
        assertThat(bd(mv.get("individualReserved"))).isEqualByComparingTo("200000");
        assertThat(bd(mv.get("individualReservedAggregate"))).isEqualByComparingTo("300000");
        assertThat(httpGet(member, funds(a)).body().size()).isEqualTo(2);                // SOAT + its own, never the admin's
        assertThat(httpGet(admin, funds(a)).body().size()).isEqualTo(3);

        // INVARIANT: virtual reserves produce no EF-09 event, no liquidity row, no transfer / expense / income and change nothing the analytics or the liquidity say
        assertThat(events(a)).isEqualTo(eventsBefore);
        assertThat(liquidityRows(a)).isEqualTo(liquidityBefore);
        assertThat(rows("account_transfers", a)).isEqualTo(transfersBefore);
        assertThat(rows("expenses", a)).isEqualTo(expensesBefore);
        assertThat(rows("incomes", a)).isEqualTo(incomesBefore);
        assertThat(bd(liquidity(admin, a, null).body().get("liquidTotal"))).isEqualByComparingTo(liquidBefore);
        assertThat(analyticsSnapshot(admin, a)).isEqualTo(analyticsBefore);

        // UTILIZATION: the expense keeps its consumption and cash; only the fund balance drops and the expense is marked as covered
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        var analyticsWithExpense = analyticsSnapshot(admin, a);
        long eventsWithExpense = events(a);
        long utilization = ok(mv(admin, a, soat, "UTILIZATION", "30000", "2026-12-19", ",\"expenseId\":" + expense));
        assertThat(balance(admin, a, soat)).isEqualByComparingTo("120000");
        assertThat(analyticsSnapshot(admin, a)).isEqualTo(analyticsWithExpense);
        assertThat(events(a)).isEqualTo(eventsWithExpense);
        JsonNode coverage = httpGet(admin, api(a) + "/expenses/" + expense + "/fund-coverage").body();
        assertThat(bd(coverage.get("covered"))).isEqualByComparingTo("30000");
        assertThat(bd(coverage.get("uncovered"))).isEqualByComparingTo("70000");
        assertThat(coverage.get("funds").get(0).get("fundId").asLong()).isEqualTo(soat);
        assertThat(jdbc.queryForObject("SELECT covered_amount FROM v_fund_expense_coverage WHERE expense_id = ?", BigDecimal.class, expense)).isEqualByComparingTo("30000");
        // a free withdrawal (no expense) is also a movement and returns the money to free
        ok(mv(admin, a, soat, "WITHDRAWAL", "20000", "2026-12-20", null));
        assertThat(dbBalance(soat)).isEqualByComparingTo("100000");
        assertThat(utilization).isPositive();

        // TRANSFERRED: the ONLY movement of money is the EF-08 transfer; the contribution just references it
        long held = fund(admin, a, "Ahorro caja", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":500000,\"targetDate\":\"2027-03-10\",\"heldFinancialAccountId\":" + e.cash());
        long transfer = transferOk(admin, a, e.bank(), e.cash(), "80000", "2026-12-19").body().get("id").asLong();
        long eventsAfterTransfer = events(a);
        long liquidityAfterTransfer = liquidityRows(a);
        long transfers = rows("account_transfers", a);
        ok(mv(admin, a, held, "CONTRIBUTION", "80000", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + transfer));
        assertThat(events(a)).isEqualTo(eventsAfterTransfer);
        assertThat(liquidityRows(a)).isEqualTo(liquidityAfterTransfer);
        assertThat(rows("account_transfers", a)).isEqualTo(transfers);
        JsonNode heldView = httpGet(admin, funds(a) + "/" + held).body();
        assertThat(heldView.get("held").get("financialAccountId").asLong()).isEqualTo(e.cash());
        JsonNode rec = heldView.get("held").get("reconciliation");
        assertThat(rec.get("status").asText()).isIn("MATCHED", "DIFFERENCE");
        assertThat(bd(rec.get("difference"))).isEqualByComparingTo(bd(heldView.get("balance")).subtract(bd(rec.get("expectedAccountShare"))));
        // the account line reflects the held reserve; free of the account = balance - held
        JsonNode line = null;
        for (JsonNode l : availability(admin, a, null).body().get("byAccount")) {
            if (l.get("financialAccountId").asLong() == e.cash()) {
                line = l;
            }
        }
        assertThat(line).isNotNull();
        assertThat(bd(line.get("reservedHeld"))).isEqualByComparingTo("80000");
        assertThat(bd(line.get("free"))).isEqualByComparingTo(bd(line.get("balance")).subtract(new BigDecimal("80000")));
        // a fund held in the account does not ALSO count as a virtual reserve: the total reserved counts it once
        BigDecimal reserved = bd(availability(admin, a, null).body().get("reserved"));
        assertThat(reserved).isEqualByComparingTo("680000");        // 100.000 + 200.000 + 300.000 + 80.000
    }

    @Test
    void totalReservedCountsEveryFundExactlyOnce() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long family = fund(fx.admin(), a, "F", "CONTINGENCY", "FAMILY", null);
        long held = fund(fx.admin(), a, "H", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long mine = fund(fx.admin(), a, "I", "CONTINGENCY", "INDIVIDUAL", ",\"heldFinancialAccountId\":" + e.bank());
        ok(mv(fx.admin(), a, family, "OPENING_BALANCE", "1000", "2026-12-10", null));
        ok(mv(fx.admin(), a, held, "OPENING_BALANCE", "2000", "2026-12-10", null));
        ok(mv(fx.admin(), a, mine, "OPENING_BALANCE", "3000", "2026-12-10", null));
        JsonNode v = availability(fx.admin(), a, null).body();
        assertThat(bd(v.get("reserved"))).isEqualByComparingTo("6000");
        // individual view of the admin: only its individual funds (no family reserve is charged twice to a person)
        JsonNode individual = availability(fx.admin(), a, "participantId=" + fx.admin().participantId()).body();
        assertThat(individual.get("scope").asText()).isEqualTo("INDIVIDUAL");
        assertThat(bd(individual.get("reserved"))).isEqualByComparingTo("3000");
        assertThat(bd(individual.get("total"))).isEqualByComparingTo(balanceOf(fx.admin(), a, e.bank(), null));
        assertThat(bd(individual.get("reserved")).add(bd(individual.get("free")))).isEqualByComparingTo(bd(individual.get("total")));
        // a member can read its own individual view but not the administrator's
        assertThat(availability(fx.member(), a, "participantId=" + fx.member().participantId()).status()).isEqualTo(200);
        assertThat(availability(fx.member(), a, "participantId=" + fx.admin().participantId()).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
    }

    @Test
    void overReservationIsAWarningThatNeverShowsReservedMoneyAsAvailable() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        BigDecimal total = bd(liquidity(fx.admin(), a, null).body().get("liquidTotal"));
        long big = fund(fx.admin(), a, "Grande", "CONTINGENCY", "FAMILY", null);
        long reserve = total.longValue() + 500_000;
        ok(mv(fx.admin(), a, big, "OPENING_BALANCE", String.valueOf(reserve), "2026-12-10", null));
        JsonNode v = availability(fx.admin(), a, null).body();
        assertThat(bd(v.get("free"))).isEqualByComparingTo("-500000");                   // real sign, never hidden
        assertThat(bd(v.get("availableToSpend"))).isEqualByComparingTo("0");
        assertThat(bd(v.get("reserved")).add(bd(v.get("free")))).isEqualByComparingTo(bd(v.get("total")));
        JsonNode over = warning(v, "OVER_RESERVED");
        assertThat(over).isNotNull();
        assertThat(over.get("details").get("scope").asText()).isEqualTo("TOTAL");
        // it neither blocks nor degrades completeness / limitations, which are the ones of the liquidity
        JsonNode liquidity = liquidity(fx.admin(), a, null).body();
        assertThat(v.get("completeness").asText()).isEqualTo(liquidity.get("completeness").asText());
        assertThat(v.get("limitations").size()).isEqualTo(liquidity.get("limitations").size());
        assertThat(e.bank()).isPositive();
    }

    @Test
    void withoutComputableLiquidityTheAvailabilityIsNotAvailableButTheFundWorks() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Sin liquidez", "CONTINGENCY", "FAMILY", null);
        ok(mv(fx.admin(), a, f, "OPENING_BALANCE", "100000", "2026-12-10", null));
        JsonNode v = availability(fx.admin(), a, null).body();
        assertThat(v.get("availability").asText()).isEqualTo("NOT_AVAILABLE");
        assertThat(v.path("total").isMissingNode() || v.path("total").isNull()).as("total is omitted when null").isTrue();
        assertThat(v.path("free").isMissingNode() || v.path("free").isNull()).as("free is omitted when null").isTrue();
        assertThat(v.path("availableToSpend").isMissingNode() || v.path("availableToSpend").isNull()).as("availableToSpend is omitted when null").isTrue();
        assertThat(bd(v.get("reserved"))).isEqualByComparingTo("100000");
        assertThat(v.get("completeness").asText()).isEqualTo("PARTIAL");
        assertThat(v.get("limitations").toString()).contains("ACCOUNT_NOT_INITIALIZED");
        assertThat(availability(fx.admin(), a, "asOf=2026-12-21").code()).isEqualTo("ASOF_IN_FUTURE");
    }

    @Test
    void summaryAddsTheSuggestionsPerCycleOfTheVisibleFunds() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        fund(fx.admin(), a, "S1", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":600000,\"targetDate\":\"2027-05-17\"");        // 6 cycles -> 100.000
        fund(fx.admin(), a, "S2", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":300000,\"targetDate\":\"2026-12-31\"");        // 1 cycle -> 300.000
        fund(fx.admin(), a, "S3", "CONTINGENCY", "FAMILY", null);                                                                  // no target -> no suggestion
        fund(fx.admin(), a, "S4", "CONTINGENCY", "INDIVIDUAL", ",\"targetAmount\":1000000,\"targetDate\":\"2027-12-20\"");
        JsonNode s = httpGet(fx.admin(), funds(a) + "/summary").body();
        assertThat(bd(s.get("totalPerCycle"))).isEqualByComparingTo(new BigDecimal("100000").add(new BigDecimal("300000")).add(new BigDecimal("77000")));   // 1.000.000 / 13 -> 76.923,08 -> 77.000
        assertThat(s.get("fundsWithoutSuggestion").asInt()).isEqualTo(1);
        assertThat(s.get("currentCycleLabel").asText()).isEqualTo("2026-12");
        // the member does not see the administrator's individual fund nor adds it to the total
        JsonNode m = httpGet(fx.member(), funds(a) + "/summary").body();
        assertThat(m.get("funds").size()).isEqualTo(3);
        assertThat(bd(m.get("totalPerCycle"))).isEqualByComparingTo("400000");
        // EF-07 cycles: retrospective cycle starting on day 15
        JsonNode cycle = httpGet(fx.admin(), funds(a) + "/summary?periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15").body();
        assertThat(cycle.get("periodType").asText()).isEqualTo("RETROSPECTIVE_CYCLE");
        assertThat(cycle.get("currentCycleLabel").asText()).isEqualTo("2027-01");
        assertThat(httpGet(fx.admin(), funds(a) + "/summary?periodType=NOPE").code()).isEqualTo("PERIOD_TYPE_INVALID");
    }
}
