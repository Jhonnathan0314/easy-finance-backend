package com.easyfinance.funds;

import com.easyfinance.liquidity.LiquidityITSupport;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-10 IT support: real JWT, business clock at 2026-12-20, synthetic data only, helpers over the funds REST API. */
public abstract class FundsITSupport extends LiquidityITSupport {

    private static final AtomicLong SEQ = new AtomicLong();

    protected static String key() {
        return "fk-" + System.nanoTime() + "-" + SEQ.incrementAndGet();
    }

    protected static String funds(long accountId) {
        return api(accountId) + "/funds";
    }

    /** extra: additional JSON members, each starting with a comma. */
    protected Reply newFund(Actor who, long a, String name, String kind, String scope, String extra) throws Exception {
        return httpPost(who, funds(a), "{\"name\":\"" + name + "\",\"kind\":\"" + kind + "\",\"scope\":\"" + scope + "\",\"idempotencyKey\":\"" + key() + "\"" + (extra == null ? "" : extra) + "}");
    }

    protected long fund(Actor who, long a, String name, String kind, String scope, String extra) throws Exception {
        Reply r = newFund(who, a, name + " " + System.nanoTime(), kind, scope, extra);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("id").asLong();
    }

    protected Reply mv(Actor who, long a, long fund, String type, String amount, String date, String extra) throws Exception {
        return mvKey(who, a, fund, type, amount, date, key(), extra);
    }

    protected Reply mvKey(Actor who, long a, long fund, String type, String amount, String date, String idempotencyKey, String extra) throws Exception {
        return httpPost(who, funds(a) + "/" + fund + "/movements", "{\"movementType\":\"" + type + "\",\"amount\":" + amount + ",\"movementDate\":\"" + date + "\",\"idempotencyKey\":\"" + idempotencyKey + "\""
                + (extra == null ? "" : extra) + "}");
    }

    protected long ok(Reply r) {
        assertThat(r.status()).as(r.body().toString()).isIn(200, 201);
        return r.body().has("movement") ? r.body().get("movement").get("id").asLong() : r.body().get("id").asLong();
    }

    protected Reply cancel(Actor who, long a, long fund, long movement, String reason) throws Exception {
        return httpPost(who, funds(a) + "/" + fund + "/movements/" + movement + "/cancel", "{\"reason\":\"" + reason + "\"}");
    }

    protected Reply replace(Actor who, long a, long fund, long movement, String type, String amount, String date, String extra) throws Exception {
        return httpPost(who, funds(a) + "/" + fund + "/movements/" + movement + "/replace", "{\"movementType\":\"" + type + "\",\"amount\":" + amount + ",\"movementDate\":\"" + date + "\",\"idempotencyKey\":\"" + key() + "\""
                + (extra == null ? "" : extra) + "}");
    }

    protected BigDecimal balance(Actor who, long a, long fund) throws Exception {
        Reply r = httpGet(who, funds(a) + "/" + fund);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return bd(r.body().get("balance"));
    }

    protected BigDecimal dbBalance(long fund) {
        return jdbc.queryForObject("SELECT balance FROM v_fund_balances WHERE fund_id = ?", BigDecimal.class, fund);
    }

    protected long rows(String table, long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE account_id = ?", Long.class, accountId);
    }

    protected Reply availability(Actor who, long a, String query) throws Exception {
        return httpGet(who, funds(a) + "/availability" + (query == null ? "" : "?" + query));
    }

    protected Reply transferOk(Actor who, long a, long from, long to, String amount, String date) throws Exception {
        Reply r = transfer(who, a, from, to, amount, date);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r;
    }
}
