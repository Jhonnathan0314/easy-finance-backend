package com.easyfinance.assets;

import com.easyfinance.funds.FundsITSupport;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-12 IT support: real JWT, business clock at 2026-12-20, synthetic data only, helpers over the assets REST API. extra: additional JSON members, each starting with a comma. */
public abstract class AssetsITSupport extends FundsITSupport {

    protected static String assets(long accountId) {
        return api(accountId) + "/assets";
    }

    /** Account fixture with a category and a payment method: synthetic expenses / incomes are inserted by SQL. */
    public record Base(Fx fx, long expCat, long incCat, long pm) {
        public long a() {
            return fx.accountId();
        }
    }

    protected Base base() {
        Fx fx = fixture();
        return new Base(fx, category(fx.accountId(), "EXPENSE"), category(fx.accountId(), "INCOME"), method(fx.accountId(), "DEBIT_CARD"));
    }

    protected long exp(Base b, int amount, String date) {
        return expense(b.a(), b.expCat(), b.pm(), b.fx().admin().participantId(), amount, date, "PAID", "SIMPLE", "ACTIVE");
    }

    protected long inc(Base b, int amount, String date) {
        return incomeRow(b.a(), b.incCat(), b.fx().admin().participantId(), amount, date, "ACTIVE");
    }

    protected Reply newAsset(Actor who, long a, String name, String kind, String scope, String extra) throws Exception {
        return httpPost(who, assets(a), "{\"name\":\"" + name + "\",\"kind\":\"" + kind + "\",\"scope\":\"" + scope + "\",\"idempotencyKey\":\"" + key() + "\"" + (extra == null ? "" : extra) + "}");
    }

    /** Creates an asset with 100 % ownership effective 2026-01-01 and returns its id. */
    protected long asset(Actor who, long a, String name, String scope, String extra) throws Exception {
        Reply r = newAsset(who, a, name + " " + System.nanoTime(), "REAL_ESTATE", scope, ",\"ownershipEffectiveFrom\":\"2026-01-01\"" + (extra == null ? "" : extra));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("asset").get("id").asLong();
    }

    protected JsonNode assetView(Actor who, long a, long asset) throws Exception {
        Reply r = httpGet(who, assets(a) + "/" + asset);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    protected Reply valuation(Actor who, long a, long asset, String date, String amount) throws Exception {
        return httpPost(who, assets(a) + "/" + asset + "/valuations", "{\"valuationDate\":\"" + date + "\",\"amount\":" + amount + ",\"method\":\"APPRAISAL\",\"idempotencyKey\":\"" + key() + "\"}");
    }

    protected long valuationOk(Actor who, long a, long asset, String date, String amount) throws Exception {
        Reply r = valuation(who, a, asset, date, amount);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("valuation").get("id").asLong();
    }

    protected Reply capitalize(Actor who, long a, long asset, String treatment, long expense, String amount) throws Exception {
        return httpPost(who, assets(a) + "/" + asset + "/capitalizations", "{\"treatment\":\"" + treatment + "\",\"expenseId\":" + expense + ",\"amount\":" + amount + ",\"idempotencyKey\":\"" + key() + "\"}");
    }

    protected long capitalizeOk(Actor who, long a, long asset, String treatment, long expense, String amount) throws Exception {
        Reply r = capitalize(who, a, asset, treatment, expense, amount);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("capitalization").get("id").asLong();
    }

    protected Reply dispose(Actor who, long a, long asset, String date, String percent, String incomesJson) throws Exception {
        return httpPost(who, assets(a) + "/" + asset + "/disposals", "{\"disposalDate\":\"" + date + "\",\"disposedPercent\":" + percent + ",\"incomes\":" + incomesJson + ",\"idempotencyKey\":\"" + key() + "\"}");
    }

    protected long disposeOk(Actor who, long a, long asset, String date, String percent, String incomesJson) throws Exception {
        Reply r = dispose(who, a, asset, date, percent, incomesJson);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("disposal").get("id").asLong();
    }

    protected static String income(long id, String amount) {
        return "{\"incomeId\":" + id + ",\"amount\":" + amount + "}";
    }

    protected Reply cancelAt(Actor who, long a, long asset, String path, long id, String reason) throws Exception {
        return httpPost(who, assets(a) + "/" + asset + "/" + path + "/" + id + "/cancel", "{\"reason\":\"" + reason + "\"}");
    }

    protected BigDecimal num(JsonNode node) {
        return node == null || node.isNull() ? null : new BigDecimal(node.asText());
    }
}
