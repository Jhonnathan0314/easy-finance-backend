package com.easyfinance.funds;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-10 final adjustments: eligible transfers (referenceable remainder), suggested contribution over the account's EF-07 cycles, close / archive with a positive balance. */
class FundsFinalAdjustmentsIT extends FundsITSupport {

    private JsonNode eligible(Actor who, long a, long fund, String query) throws Exception {
        Reply r = httpGet(who, funds(a) + "/" + fund + "/eligible-transfers" + (query == null ? "" : "?" + query));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private JsonNode line(JsonNode view, long transferId) {
        for (JsonNode t : view.get("transfers")) {
            if (t.get("transferId").asLong() == transferId) {
                return t;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ 3. eligible transfers
    @Test
    void eligibleTransfersShowTheReferencedAndRemainingAmountsWithTheSameGuardAsTheContribution() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long held = fund(admin, a, "Held E", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long held2 = fund(admin, a, "Held E2", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long virtual = fund(admin, a, "Virtual E", "CONTINGENCY", "FAMILY", null);
        long t = transferOk(admin, a, e.bank(), e.cash(), "100000", "2026-12-19").body().get("id").asLong();
        long cancelled = transferOk(admin, a, e.bank(), e.cash(), "9000", "2026-12-19").body().get("id").asLong();
        assertThat(httpPost(admin, api(a) + "/transfers/" + cancelled + "/cancel", "{\"reason\":\"error\"}").status()).isEqualTo(200);
        long toBank = transferOk(admin, a, e.cash(), e.bank(), "5000", "2026-12-19").body().get("id").asLong();        // other destination
        long liability = transferOk(admin, a, e.bank(), e.card(), "7000", "2026-12-19").body().get("id").asLong();     // LIABILITY_PAYMENT

        JsonNode v = eligible(admin, a, held, null);
        assertThat(v.get("heldFinancialAccountId").asLong()).isEqualTo(e.cash());
        assertThat(line(v, cancelled)).as("cancelled transfers are not eligible").isNull();
        assertThat(line(v, toBank)).as("another destination").isNull();
        assertThat(line(v, liability)).as("liabilities are not ASSET_TRANSFER").isNull();
        JsonNode l = line(v, t);
        assertThat(bd(l.get("amount"))).isEqualByComparingTo("100000");
        assertThat(bd(l.get("referenced"))).isEqualByComparingTo("0");
        assertThat(bd(l.get("remaining"))).isEqualByComparingTo("100000");
        assertThat(l.get("date").asText()).isEqualTo("2026-12-19");
        assertThat(l.get("fromFinancialAccountId").asLong()).isEqualTo(e.bank());
        assertThat(v.get("transfers").get(0).get("transferId").asLong()).as("newest first").isEqualTo(t);
        assertThat(line(v, 0L)).isNull();
        int size = v.get("transfers").size();

        // after a contribution (any fund): referenced / remaining follow the accumulated guard
        String ref = ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + t;
        long c1 = ok(mv(admin, a, held, "CONTRIBUTION", "60000", "2026-12-19", ref));
        l = line(eligible(admin, a, held2, null), t);                                       // referenced by ANOTHER fund of the same account: counts as well
        assertThat(bd(l.get("referenced"))).isEqualByComparingTo("60000");
        assertThat(bd(l.get("remaining"))).isEqualByComparingTo("40000");
        // the remainder is exactly what the contribution guard accepts
        assertThat(mv(admin, a, held2, "CONTRIBUTION", "40001", "2026-12-19", ref).code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");
        long c2 = ok(mv(admin, a, held2, "CONTRIBUTION", "40000", "2026-12-19", ref));
        JsonNode exhausted = eligible(admin, a, held, null);
        assertThat(line(exhausted, t)).as("fully referenced: remaining 0 is not listed").isNull();
        assertThat(exhausted.get("transfers").size()).isEqualTo(size - 1);
        // cancelling a contribution returns its amount
        assertThat(cancel(admin, a, held2, c2, "error").status()).isEqualTo(200);
        assertThat(bd(line(eligible(admin, a, held, null), t).get("remaining"))).isEqualByComparingTo("40000");
        // replacing: with replacingMovementId its own reference is not counted against the remainder
        JsonNode forReplace = eligible(admin, a, held, "replacingMovementId=" + c1);
        assertThat(forReplace.get("replacingMovementId").asLong()).isEqualTo(c1);
        assertThat(bd(line(forReplace, t).get("referenced"))).isEqualByComparingTo("0");
        assertThat(bd(line(forReplace, t).get("remaining"))).isEqualByComparingTo("100000");
        assertThat(replace(admin, a, held, c1, "CONTRIBUTION", "100000", "2026-12-19", ref).status()).isEqualTo(201);
        assertThat(line(eligible(admin, a, held, null), t)).isNull();
        assertThat(httpGet(admin, funds(a) + "/" + held + "/eligible-transfers?replacingMovementId=99999999").code()).isEqualTo("FUND_MOVEMENT_NOT_FOUND");
        // a fund without held account: empty list; read-only (no rows written)
        long movements = rows("fund_movements", a);
        JsonNode none = eligible(admin, a, virtual, null);
        assertThat(none.get("transfers").size()).isZero();
        assertThat(none.path("heldFinancialAccountId").isMissingNode() || none.get("heldFinancialAccountId").isNull()).isTrue();
        assertThat(rows("fund_movements", a)).isEqualTo(movements);
        // a member reads a FAMILY fund; a cancelled transfer that was referenced earlier never shows up
        assertThat(eligible(fx.member(), a, held2, null).get("transfers").size()).isEqualTo(size - 1);
    }

    @Test
    void eligibleTransfersAreIsolatedAndPrivate() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long own = financialAccount(fx.admin(), a, "Ahorro propio " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        assertThat(opening(fx.admin(), a, own, "2026-12-14", "0").status()).isEqualTo(200);
        long individual = fund(fx.admin(), a, "Individual E", "CONTINGENCY", "INDIVIDUAL", ",\"heldFinancialAccountId\":" + own);
        long t = transferOk(fx.admin(), a, e.bank(), own, "1000", "2026-12-19").body().get("id").asLong();
        assertThat(line(eligible(fx.admin(), a, individual, null), t)).isNotNull();
        assertThat(httpGet(fx.member(), funds(a) + "/" + individual + "/eligible-transfers").code()).isEqualTo("FUND_NOT_FOUND");   // privacy: the fund does not exist for the member
        assertThat(httpGet(fx.outsider(), funds(a) + "/" + individual + "/eligible-transfers").status()).isEqualTo(404);               // not a member of the account
        assertThat(httpGet(fx.outsider(), funds(fx.otherAccountId()) + "/" + individual + "/eligible-transfers").code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(fx.admin(), funds(a) + "/99999999/eligible-transfers").code()).isEqualTo("FUND_NOT_FOUND");
    }

    // ------------------------------------------------------------------------------------------------ 4. suggested contribution over the account cycles
    private void config(long accountId, int day, int year, int month) {
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?, ?, ?, ?)", accountId, day, year, month);
    }

    @Test
    void suggestedContributionUsesTheOperativeCyclesOfTheAccountWithOverride() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long plain = fund(fx.outsider(), fx.otherAccountId(), "Sin ciclo", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1200000,\"targetDate\":\"2027-02-14\"");
        long f = fund(admin, a, "Ciclo 15", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1200000,\"targetDate\":\"2027-02-14\"");
        long onBoundary = fund(admin, a, "Limite 15", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1200000,\"targetDate\":\"2027-02-15\"");
        long month = fund(admin, a, "Mes", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1200000,\"targetDate\":\"2027-02-10\",\"targetDatePrecision\":\"MONTH\"");
        // no validity yet (business day 2026-12-20): calendar months, nothing changed for existing accounts
        JsonNode s0 = httpGet(admin, funds(a) + "/" + f).body().get("suggestedContribution");
        assertThat(s0.get("periodType").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(s0.get("cycleSource").asText()).isEqualTo("ACCOUNT_CONFIG");
        assertThat(s0.get("cycleStartDay").asInt()).isEqualTo(1);
        assertThat(s0.get("currentCycleLabel").asText()).isEqualTo("2026-12");
        assertThat(s0.get("remainingCycles").asInt()).isEqualTo(3);
        assertThat(bd(s0.get("perCycle"))).isEqualByComparingTo("400000");

        config(a, 15, 2027, 1);                                                      // calendar until 2026-12, cycle 15-14 from the 2027-01 label (opens 2026-12-15)
        JsonNode s = httpGet(admin, funds(a) + "/" + f).body().get("suggestedContribution");
        assertThat(s.get("periodType").asText()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(s.get("cycleSource").asText()).isEqualTo("ACCOUNT_CONFIG");
        assertThat(s.get("cycleStartDay").asInt()).isEqualTo(15);
        assertThat(s.get("cycleTransition").asBoolean()).isFalse();
        assertThat(s.get("currentCycleLabel").asText()).isEqualTo("2027-01");           // today 2026-12-20 is inside 2026-12-15..2027-01-14
        assertThat(s.get("currentCycleStart").asText()).isEqualTo("2026-12-15");
        assertThat(s.get("currentCycleEnd").asText()).isEqualTo("2027-01-14");
        assertThat(s.get("remainingCycles").asInt()).isEqualTo(2);                       // 2027-01, 2027-02 (02-14 closes label 2027-02)
        assertThat(bd(s.get("perCycle"))).isEqualByComparingTo("600000");
        // target on the first day of the next cycle: belongs to label 2027-03
        JsonNode b = httpGet(admin, funds(a) + "/" + onBoundary).body().get("suggestedContribution");
        assertThat(b.get("remainingCycles").asInt()).isEqualTo(3);
        assertThat(bd(b.get("perCycle"))).isEqualByComparingTo("400000");
        // MONTH precision: range between the first and the last day of the month (labels 2027-02 / 2027-03)
        JsonNode m = httpGet(admin, funds(a) + "/" + month).body().get("suggestedContribution");
        assertThat(m.get("approximate").asBoolean()).isTrue();
        assertThat(m.get("remainingCycles").asInt()).isEqualTo(2);
        assertThat(m.get("remainingCyclesMax").asInt()).isEqualTo(3);
        assertThat(bd(m.get("rangeMin"))).isEqualByComparingTo("400000");
        assertThat(bd(m.get("rangeMax"))).isEqualByComparingTo("600000");
        // the list and the summary use the same cycles
        for (JsonNode x : httpGet(admin, funds(a)).body()) {
            assertThat(x.get("suggestedContribution").get("currentCycleLabel").asText()).isEqualTo("2027-01");
        }
        JsonNode summary = httpGet(admin, funds(a) + "/summary").body();
        assertThat(summary.get("periodType").asText()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(summary.get("cycleSource").asText()).isEqualTo("ACCOUNT_CONFIG");
        assertThat(summary.get("cycleStartDay").asInt()).isEqualTo(15);
        assertThat(summary.get("currentCycleLabel").asText()).isEqualTo("2027-01");
        assertThat(summary.get("currentCycleStart").asText()).isEqualTo("2026-12-15");
        assertThat(bd(summary.get("totalPerCycle"))).isEqualByComparingTo("1600000");   // 600.000 + 400.000 + 600.000 (MONTH: conservative = rangeMax)
        // the contribution response carries the fund view with the same cycles
        JsonNode moved = mv(admin, a, f, "CONTRIBUTION", "100000", "2026-12-20", null).body().get("fund").get("suggestedContribution");
        assertThat(moved.get("currentCycleLabel").asText()).isEqualTo("2027-01");
        assertThat(bd(moved.get("perCycle"))).isEqualByComparingTo("550000");           // (1.200.000 - 100.000) / 2

        // explicit override: calendar months and a retrospective cycle are still available, and the other account is untouched
        JsonNode cal = httpGet(admin, funds(a) + "/" + f + "?periodType=CALENDAR_MONTH").body().get("suggestedContribution");
        assertThat(cal.get("cycleSource").asText()).isEqualTo("OVERRIDE");
        assertThat(cal.get("periodType").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(cal.get("currentCycleLabel").asText()).isEqualTo("2026-12");
        assertThat(cal.get("remainingCycles").asInt()).isEqualTo(3);
        JsonNode retro = httpGet(admin, funds(a) + "/" + f + "?periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15").body().get("suggestedContribution");
        assertThat(retro.get("cycleSource").asText()).isEqualTo("OVERRIDE");
        assertThat(retro.get("currentCycleLabel").asText()).isEqualTo("2027-01");
        assertThat(httpGet(admin, funds(a) + "/" + f + "?periodType=FINANCIAL_CYCLE").body().get("suggestedContribution").get("cycleStartDay").asInt()).isEqualTo(15);
        assertThat(httpGet(admin, funds(a) + "/" + f + "?periodType=NOPE").code()).isEqualTo("PERIOD_TYPE_INVALID");
        JsonNode other = httpGet(fx.outsider(), funds(fx.otherAccountId()) + "/" + plain).body().get("suggestedContribution");
        assertThat(other.get("periodType").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(other.get("currentCycleLabel").asText()).isEqualTo("2026-12");
        assertThat(other.get("remainingCycles").asInt()).isEqualTo(3);
    }

    @Test
    void aValidityPendingAfterTheCurrentCycleKeepsTheTransitionPeriodOnce() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        config(a, 15, 2027, 2);                                                       // 2027-01 stays a calendar-shaped label: 2027-01 = 01-01..01-14 (transition), 2027-02 = 01-15..02-14
        long f = fund(fx.admin(), a, "Transicion", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":900000,\"targetDate\":\"2027-03-14\"");
        JsonNode s = httpGet(fx.admin(), funds(a) + "/" + f).body().get("suggestedContribution");
        assertThat(s.get("currentCycleLabel").asText()).isEqualTo("2026-12");           // 2026-12-01..2026-12-31, not a transition
        assertThat(s.get("cycleTransition").asBoolean()).isFalse();
        assertThat(s.get("currentCycleEnd").asText()).isEqualTo("2026-12-31");
        assertThat(s.get("remainingCycles").asInt()).isEqualTo(4);                       // 2026-12, 2027-01 (transition, 01-01..01-14), 2027-02, 2027-03
        assertThat(bd(s.get("perCycle"))).isEqualByComparingTo("225000");
    }

    // ------------------------------------------------------------------------------------------------ 5. close / archive with a positive balance
    private BigDecimal reserved(Actor who, long a) throws Exception {
        return bd(availability(who, a, null).body().get("reserved"));
    }

    private JsonNode warning(JsonNode availability, String code) {
        for (JsonNode w : availability.get("dataWarnings")) {
            if (w.get("code").asText().equals(code)) {
                return w;
            }
        }
        return null;
    }

    @Test
    void closingWithBalanceNeedsExplicitConfirmationAndNeverReleasesTheReserveInSilence() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Cierre", "CONTINGENCY", "FAMILY", null);
        long other = fund(admin, a, "Otro cierre", "CONTINGENCY", "INDIVIDUAL", null);
        ok(mv(admin, a, f, "CONTRIBUTION", "400", "2026-12-10", null));
        ok(mv(admin, a, other, "CONTRIBUTION", "50", "2026-12-10", null));
        assertThat(reserved(admin, a)).isEqualByComparingTo("450");
        long movements = rows("fund_movements", a);
        int audits = auditTotal(a);
        String url = funds(a) + "/" + f;

        // without confirmation / without reason: 422, nothing changes (state, reserve, audit)
        for (String body : new String[]{"{}", "{\"reason\":\"fin\"}", "{\"confirmReleaseBalance\":true}", "{\"reason\":\" \",\"confirmReleaseBalance\":true}", "{\"reason\":\"fin\",\"confirmReleaseBalance\":false}"}) {
            Reply r = httpPost(admin, url + "/close", body);
            assertThat(r.status()).as(body).isEqualTo(422);
            assertThat(r.code()).isEqualTo("FUND_CLOSE_REQUIRES_CONFIRMATION");
            assertThat(r.body().toString()).contains("400");
        }
        assertThat(httpGet(admin, url).body().get("state").asText()).isEqualTo("ACTIVE");
        assertThat(reserved(admin, a)).isEqualByComparingTo("450");
        assertThat(auditTotal(a)).isEqualTo(audits);
        // archiving with a balance: always 422 (ACTIVE or CLOSED)
        assertThat(httpPost(admin, url + "/archive", "{\"reason\":\"x\",\"confirmReleaseBalance\":true}").code()).isEqualTo("FUND_BALANCE_NOT_ZERO");

        // confirmed close: balance and movements are kept, the money is released explicitly, with trace
        Reply closed = httpPost(admin, url + "/close", "{\"reason\":\"meta cumplida\",\"confirmReleaseBalance\":true}");
        assertThat(closed.status()).isEqualTo(200);
        assertThat(closed.body().get("state").asText()).isEqualTo("CLOSED");
        assertThat(bd(closed.body().get("balance"))).isEqualByComparingTo("400");
        assertThat(rows("fund_movements", a)).isEqualTo(movements);
        assertThat(auditTotal(a)).isEqualTo(audits + 1);
        String meta = jdbc.queryForObject("SELECT metadata_json::text FROM audit_events WHERE account_id = ? AND event_type = 'FUND_CLOSED' AND aggregate_id = ?", String.class, a, f);
        assertThat(meta).contains("meta cumplida").contains("\"reserveReleased\": true").contains("400");
        JsonNode av = availability(admin, a, null).body();
        assertThat(bd(av.get("reserved"))).isEqualByComparingTo("50");
        JsonNode w = warning(av, "RESERVE_RELEASED_BY_CLOSE");
        assertThat(w).isNotNull();
        assertThat(w.get("details").get("fundId").asLong()).isEqualTo(f);
        assertThat(bd(w.get("details").get("balance"))).isEqualByComparingTo("400");
        assertThat(httpPost(admin, url + "/archive", "{}").code()).isEqualTo("FUND_BALANCE_NOT_ZERO");
        // repeating the close is the usual 200 replay (no new audit)
        assertThat(httpPost(admin, url + "/close", "{}").body().get("replayed").asBoolean()).isTrue();
        assertThat(auditTotal(a)).isEqualTo(audits + 1);
        // a MEMBER does not learn anything about an individual closed fund of the administrator
        assertThat(httpPost(admin, funds(a) + "/" + other + "/close", "{\"reason\":\"fin\",\"confirmReleaseBalance\":true}").status()).isEqualTo(200);
        JsonNode memberView = availability(fx.member(), a, null).body();
        assertThat(memberView.toString()).doesNotContain("Otro cierre");
        assertThat(memberView.get("dataWarnings").size()).isEqualTo(1);                 // only the family fund

        // reopening restores the reserve and the warning disappears
        assertThat(httpPost(admin, url + "/reopen", "{}").body().get("state").asText()).isEqualTo("ACTIVE");
        JsonNode after = availability(admin, a, null).body();
        assertThat(bd(after.get("reserved"))).isEqualByComparingTo("400");
        assertThat(warning(after, "RESERVE_RELEASED_BY_CLOSE").get("details").get("fundId").asLong()).isEqualTo(other);
        assertThat(bd(httpGet(admin, url).body().get("balance"))).isEqualByComparingTo("400");

        // a zero balance closes without any confirmation, and archive works with zero
        ok(mv(admin, a, f, "WITHDRAWAL", "400", "2026-12-11", null));
        assertThat(httpPost(admin, url + "/close", "{}").status()).isEqualTo(200);
        assertThat(httpPost(admin, url + "/archive", "{}").body().get("state").asText()).isEqualTo("ARCHIVED");
        // the member can close its own individual fund with a balance only with confirmation too
        long mine = fund(fx.member(), a, "Del miembro", "CONTINGENCY", "INDIVIDUAL", null);
        ok(mv(fx.member(), a, mine, "CONTRIBUTION", "20", "2026-12-10", null));
        assertThat(httpPost(fx.member(), funds(a) + "/" + mine + "/close", "{}").code()).isEqualTo("FUND_CLOSE_REQUIRES_CONFIRMATION");
        assertThat(httpPost(fx.member(), funds(a) + "/" + mine + "/close", "{\"reason\":\"ok\",\"confirmReleaseBalance\":true}").status()).isEqualTo(200);
    }
}
