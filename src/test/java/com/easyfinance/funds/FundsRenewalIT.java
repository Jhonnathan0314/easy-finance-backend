package com.easyfinance.funds;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-10 renewal of goals and periodic due dates: movements and the remaining balance are kept, the previous target goes to the history, idempotent, audited, CLOSED -> ACTIVE. */
class FundsRenewalIT extends FundsITSupport {

    private String renew(String amount, String date, String key, String extra) {
        return "{\"targetAmount\":" + amount + ",\"targetDate\":\"" + date + "\",\"reason\":\"nuevo ciclo\",\"idempotencyKey\":\"" + key + "\"" + (extra == null ? "" : extra) + "}";
    }

    @Test
    void renewingARecurringFundKeepsMovementsAndRemainingBalanceAndRecordsTheHistory() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "SOAT", "RECURRING", "FAMILY", ",\"expectedAmount\":600000,\"recurrenceMonths\":12,\"targetDate\":\"2026-12-31\"");
        ok(mv(admin, a, f, "OPENING_BALANCE", "200000", "2026-10-01", null));
        ok(mv(admin, a, f, "CONTRIBUTION", "400000", "2026-12-01", null));
        long expense = expense(a, category(a, "EXPENSE"), method(a, "CASH"), admin.participantId(), 600_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        ok(mv(admin, a, f, "UTILIZATION", "550000", "2026-12-19", ",\"expenseId\":" + expense));
        assertThat(dbBalance(f)).isEqualByComparingTo("50000");                          // the due date was paid; 50.000 remain
        long movements = rows("fund_movements", a);
        long audits = auditCount(a, "FUND_RENEWED");

        String key = key();
        Reply r = httpPost(admin, funds(a) + "/" + f + "/renew", renew("650000", "2027-12-31", key, ",\"expectedAmount\":650000,\"recurrenceMonths\":12"));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        assertThat(r.body().get("replayed").asBoolean()).isFalse();
        JsonNode fund = r.body().get("fund");
        assertThat(fund.get("renewalCount").asInt()).isEqualTo(1);
        assertThat(bd(fund.get("balance"))).isEqualByComparingTo("50000");                 // remaining balance kept
        assertThat(bd(fund.get("target").get("amount"))).isEqualByComparingTo("650000");
        assertThat(bd(fund.get("shortfall"))).isEqualByComparingTo("600000");              // shortfall considers the remaining balance
        JsonNode suggestion = fund.get("suggestedContribution");
        assertThat(suggestion.get("remainingCycles").asInt()).isEqualTo(13);               // 2026-12 .. 2027-12
        assertThat(bd(suggestion.get("perCycle"))).isEqualByComparingTo("47000");          // 600.000 / 13 = 46.153,85 -> 47.000
        assertThat(rows("fund_movements", a)).isEqualTo(movements);                         // history of movements intact
        JsonNode renewal = r.body().get("renewal");
        assertThat(renewal.get("changeType").asText()).isEqualTo("RENEWAL");
        assertThat(renewal.get("sequenceNumber").asInt()).isEqualTo(1);
        assertThat(bd(renewal.get("balanceAtChange"))).isEqualByComparingTo("50000");
        assertThat(bd(renewal.get("previousTarget").get("amount"))).isEqualByComparingTo("600000");
        assertThat(renewal.get("previousTarget").get("date").asText()).isEqualTo("2026-12-31");
        assertThat(renewal.get("newTarget").get("date").asText()).isEqualTo("2027-12-31");
        assertThat(renewal.get("reason").asText()).isEqualTo("nuevo ciclo");
        assertThat(renewal.get("changedBy").asLong()).isEqualTo(admin.userId());
        assertThat(auditCount(a, "FUND_RENEWED")).isEqualTo(audits + 1);

        // idempotent: same key and content replays, nothing written; different content conflicts
        Reply replay = httpPost(admin, funds(a) + "/" + f + "/renew", renew("650000", "2027-12-31", key, ",\"expectedAmount\":650000,\"recurrenceMonths\":12"));
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        assertThat(replay.body().get("fund").get("renewalCount").asInt()).isEqualTo(1);
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("700000", "2027-12-31", key, ",\"expectedAmount\":700000,\"recurrenceMonths\":12")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(auditCount(a, "FUND_RENEWED")).isEqualTo(audits + 1);

        // a second renewal accumulates the history in order; the history is immutable
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("700000", "2028-12-31", key(), ",\"expectedAmount\":700000,\"recurrenceMonths\":12")).status()).isEqualTo(201);
        JsonNode history = httpGet(admin, funds(a) + "/" + f + "/target-history").body();
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(1).get("sequenceNumber").asInt()).isEqualTo(2);
        assertThat(bd(history.get(1).get("previousTarget").get("amount"))).isEqualByComparingTo("650000");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE fund_target_history SET reason = 'x' WHERE account_id = ?", a)).hasMessageContaining("trg_fund_target_history_immutable");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("DELETE FROM fund_target_history WHERE account_id = ?", a)).hasMessageContaining("trg_fund_target_history_immutable");
    }

    @Test
    void aClosedFundIsReopenedByRenewingItAndKeepsItsBalance() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Viaje", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1000000,\"targetDate\":\"2027-02-10\"");
        ok(mv(admin, a, f, "CONTRIBUTION", "300000", "2026-12-10", null));
        assertThat(httpPost(admin, funds(a) + "/" + f + "/close", "{\"reason\":\"fin\",\"confirmReleaseBalance\":true}").body().get("state").asText()).isEqualTo("CLOSED");
        // a closed fund cannot be renewed into the past and a RECURRING-only field is refused
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("1", "2026-12-19", key(), null)).code()).isEqualTo("FUND_TARGET_INVALID");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("1", "2027-12-19", key(), ",\"expectedAmount\":5")).code()).isEqualTo("FUND_TARGET_INVALID");
        Reply r = httpPost(admin, funds(a) + "/" + f + "/renew", renew("1500000", "2027-06-30", key(), null));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        JsonNode fund = r.body().get("fund");
        assertThat(fund.get("state").asText()).isEqualTo("ACTIVE");
        assertThat(bd(fund.get("balance"))).isEqualByComparingTo("300000");
        assertThat(r.body().get("renewal").get("previousState").asText()).isEqualTo("CLOSED");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "1", "2026-12-20", null).status()).isEqualTo(201);       // accepts movements again
        // an archived fund cannot be renewed, a missing target in the renewal is refused
        ok(mv(admin, a, f, "WITHDRAWAL", "300001", "2026-12-20", null));
        assertThat(httpPost(admin, funds(a) + "/" + f + "/archive", "{}").body().get("state").asText()).isEqualTo("ARCHIVED");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("1500000", "2027-06-30", key(), null)).code()).isEqualTo("FUND_NOT_ACTIVE");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", "{\"idempotencyKey\":\"" + key() + "\"}").code()).isIn("FUND_TARGET_INVALID", "FUND_NOT_ACTIVE");
        assertThat(new BigDecimal(rows("fund_target_history", a))).isEqualByComparingTo("1");
    }

    @Test
    void rejectedRenewalsWriteNothing() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Sin cambios", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1000,\"targetDate\":\"2027-02-10\"");
        long audits = auditTotal(a);
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("0", "2027-06-30", key(), null)).code()).isEqualTo("FUND_TARGET_INVALID");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/renew", renew("100", "2027-06-30", "short", null)).code()).isEqualTo("IDEMPOTENCY_KEY_INVALID");
        assertThat(rows("fund_target_history", a)).isZero();
        assertThat(auditTotal(a)).isEqualTo(audits);
        assertThat(httpGet(admin, funds(a) + "/" + f).body().get("renewalCount").asInt()).isZero();
    }
}
