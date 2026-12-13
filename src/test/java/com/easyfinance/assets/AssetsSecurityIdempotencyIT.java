package com.easyfinance.assets;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** EF-12 security (real JWT: 401, 404 for outsiders, ADMIN / MEMBER matrix (read = every member, write = admin or owner), archived account), idempotency, audit of every write, optimistic lock, immutability of the records. */
class AssetsSecurityIdempotencyIT extends AssetsITSupport {

    private int status(String method, String url, String token, String body) throws Exception {
        var builder = method.equals("GET") ? get(url) : post(url);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andReturn().getResponse().getStatus();
    }

    @Test
    void withoutValidTokenEveryEndpointIs401() throws Exception {
        Fx fx = fixture();
        String base = assets(fx.accountId());
        for (String token : new String[]{null, expiredToken(fx.admin()), forgedToken(fx.admin())}) {
            assertThat(status("GET", base, token, null)).isEqualTo(401);
            assertThat(status("GET", base + "/1", token, null)).isEqualTo(401);
            assertThat(status("POST", base, token, "{}")).isEqualTo(401);
            assertThat(status("POST", base + "/1/valuations", token, "{}")).isEqualTo(401);
            assertThat(status("POST", base + "/1/capitalizations", token, "{}")).isEqualTo(401);
            assertThat(status("POST", base + "/1/disposals", token, "{}")).isEqualTo(401);
            assertThat(status("GET", base + "/capitalization-candidates", token, null)).isEqualTo(401);
            assertThat(status("GET", api(fx.accountId()) + "/analytics/net-worth", token, null)).isEqualTo(401);
            assertThat(status("GET", api(fx.accountId()) + "/analytics/net-worth/changes?from=2026-12-01&to=2026-12-10", token, null)).isEqualTo(401);
        }
    }

    @Test
    void outsidersSeeNothingAndTheMemberMatrixIsEnforced() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        Actor member = b.fx().member();
        Actor outsider = b.fx().outsider();
        long family = asset(admin, a, "Familiar", "FAMILY", null);
        long adminOwn = asset(admin, a, "Del admin", "INDIVIDUAL", ",\"ownerParticipantId\":" + admin.participantId());
        valuationOk(admin, a, adminOwn, "2026-12-01", "777000");
        assertThat(httpGet(outsider, assets(a)).status()).isEqualTo(404);
        assertThat(httpGet(outsider, assets(a) + "/" + family).status()).isEqualTo(404);
        assertThat(httpGet(outsider, api(a) + "/analytics/net-worth").status()).isEqualTo(404);
        assertThat(valuation(outsider, a, family, "2026-12-01", "1").status()).isEqualTo(404);
        // a member reads the family asset but cannot write it; it creates / manages ITS individual assets only
        assertThat(httpGet(member, assets(a) + "/" + family).status()).isEqualTo(200);
        Reply denied = valuation(member, a, family, "2026-12-02", "1");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.code()).isEqualTo("ASSET_OPERATION_NOT_ALLOWED");
        assertThat(newAsset(member, a, "Intento familiar", "VEHICLE", "FAMILY", ",\"ownershipEffectiveFrom\":\"2026-01-01\"").code()).isEqualTo("ASSET_OPERATION_NOT_ALLOWED");
        assertThat(newAsset(member, a, "Ajeno", "VEHICLE", "INDIVIDUAL", ",\"ownerParticipantId\":" + admin.participantId() + ",\"ownershipEffectiveFrom\":\"2026-01-01\"").code()).isEqualTo("ASSET_OPERATION_NOT_ALLOWED");
        long mine = asset(member, a, "Mi moto", "INDIVIDUAL", null);
        assertThat(valuation(member, a, mine, "2026-12-01", "5000000").status()).isEqualTo(201);
        assertThat(dispose(member, a, family, "2026-12-10", "10", "[" + income(inc(b, 100, "2026-12-09"), "100") + "]").status()).isEqualTo(403);
        // read = every active member (contract): the member sees the individual asset of the administrator but cannot write it
        assertThat(httpGet(member, assets(a)).body().size()).isEqualTo(3);
        assertThat(httpGet(member, assets(a) + "/" + adminOwn).status()).isEqualTo(200);
        assertThat(valuation(member, a, adminOwn, "2026-12-03", "1").code()).isEqualTo("ASSET_OPERATION_NOT_ALLOWED");
        assertThat(httpGet(admin, assets(a)).body().size()).isEqualTo(3);
        // an administrator can manage the member's individual asset
        assertThat(valuation(admin, a, mine, "2026-12-04", "5100000").status()).isEqualTo(201);
    }

    @Test
    void archivedAccountRejectsWritesButAllowsReads() throws Exception {
        Base b = base();
        long a = b.a();
        long asset = asset(b.fx().admin(), a, "Casa", "FAMILY", null);
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", a);
        assertThat(valuation(b.fx().admin(), a, asset, "2026-12-01", "1").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(newAsset(b.fx().admin(), a, "Otra", "OTHER", "FAMILY", ",\"ownershipEffectiveFrom\":\"2026-01-01\"").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpGet(b.fx().member(), assets(a) + "/" + asset).status()).isEqualTo(200);
        assertThat(httpGet(b.fx().member(), api(a) + "/analytics/net-worth").status()).isEqualTo(200);
    }

    @Test
    void idempotencyReplaysAndDifferentContentConflictsOnEveryWrite() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        String k = key();
        String body = "{\"name\":\"Idem " + System.nanoTime() + "\",\"kind\":\"LAND\",\"scope\":\"FAMILY\",\"ownershipEffectiveFrom\":\"2026-01-01\",\"idempotencyKey\":\"" + k + "\"}";
        Reply first = httpPost(admin, assets(a), body);
        Reply replay = httpPost(admin, assets(a), body);
        assertThat(first.status()).isEqualTo(201);
        assertThat(first.body().get("replayed").asBoolean()).isFalse();
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        assertThat(replay.body().get("asset").get("id").asLong()).isEqualTo(first.body().get("asset").get("id").asLong());
        assertThat(httpPost(admin, assets(a), body.replace("\"kind\":\"LAND\"", "\"kind\":\"VEHICLE\"")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("assets", a)).isEqualTo(1);
        long asset = first.body().get("asset").get("id").asLong();

        String vk = key();
        String valuation = "{\"valuationDate\":\"2026-12-01\",\"amount\":900,\"method\":\"APPRAISAL\",\"idempotencyKey\":\"" + vk + "\"}";
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/valuations", valuation).status()).isEqualTo(201);
        Reply vr = httpPost(admin, assets(a) + "/" + asset + "/valuations", valuation);
        assertThat(vr.status()).isEqualTo(200);
        assertThat(vr.body().get("replayed").asBoolean()).isTrue();
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/valuations", valuation.replace("\"amount\":900", "\"amount\":901")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("asset_valuations", a)).isEqualTo(1);

        long expense = exp(b, 1000, "2026-12-10");
        String ck = key();
        String cap = "{\"treatment\":\"IMPROVEMENT\",\"expenseId\":" + expense + ",\"amount\":600,\"idempotencyKey\":\"" + ck + "\"}";
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/capitalizations", cap).status()).isEqualTo(201);
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/capitalizations", cap).body().get("replayed").asBoolean()).isTrue();
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/capitalizations", cap.replace("\"amount\":600", "\"amount\":500")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("asset_capitalizations", a)).isEqualTo(1);

        long income = inc(b, 5000, "2026-12-11");
        String dk = key();
        String disposal = "{\"disposalDate\":\"2026-12-12\",\"disposedPercent\":30,\"incomes\":[" + income(income, "5000") + "],\"idempotencyKey\":\"" + dk + "\"}";
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/disposals", disposal).status()).isEqualTo(201);
        Reply dr = httpPost(admin, assets(a) + "/" + asset + "/disposals", disposal);
        assertThat(dr.status()).isEqualTo(200);
        assertThat(dr.body().get("replayed").asBoolean()).isTrue();
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/disposals", disposal.replace("\"disposedPercent\":30", "\"disposedPercent\":31")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("asset_disposals", a)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_ownership_versions WHERE asset_id = ? AND origin = 'DISPOSAL'", Long.class, asset)).isEqualTo(1L);
    }

    @Test
    void everyWriteIsAuditedAndAFailedWriteLeavesNoTrace() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Auditada", "FAMILY", null);
        assertThat(auditCount(a, "ASSET_CREATED")).isEqualTo(1);
        long v = valuationOk(admin, a, asset, "2026-12-01", "1000");
        assertThat(auditCount(a, "ASSET_VALUATION_CREATED")).isEqualTo(1);
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/ownership", "{\"effectiveFrom\":\"2026-12-02\",\"percent\":50,\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);
        assertThat(auditCount(a, "ASSET_OWNERSHIP_ADJUSTED")).isEqualTo(1);
        long expense = exp(b, 1000, "2026-12-10");
        long cap = capitalizeOk(admin, a, asset, "ACQUISITION", expense, "1000");
        assertThat(auditCount(a, "ASSET_CAPITALIZED")).isEqualTo(1);
        long income = inc(b, 400, "2026-12-11");
        long disposal = disposeOk(admin, a, asset, "2026-12-12", "10", "[" + income(income, "400") + "]");
        assertThat(auditCount(a, "ASSET_DISPOSED")).isEqualTo(1);
        assertThat(cancelAt(admin, a, asset, "disposals", disposal, "x").status()).isEqualTo(200);
        assertThat(auditCount(a, "ASSET_DISPOSAL_CANCELLED")).isEqualTo(1);
        assertThat(cancelAt(admin, a, asset, "capitalizations", cap, "x").status()).isEqualTo(200);
        assertThat(auditCount(a, "ASSET_CAPITALIZATION_CANCELLED")).isEqualTo(1);
        assertThat(cancelAt(admin, a, asset, "valuations", v, "x").status()).isEqualTo(200);
        assertThat(auditCount(a, "ASSET_VALUATION_CANCELLED")).isEqualTo(1);
        // atomic failure: nothing persisted, nothing audited
        int audits = auditTotal(a);
        long rowsBefore = rows("asset_disposals", a) + rows("asset_ownership_versions", a) + rows("asset_capitalizations", a);
        assertThat(dispose(admin, a, asset, "2026-12-13", "10", "[" + income(income, "999999") + "]").status()).isIn(404, 422);
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", expense, "99999999").status()).isEqualTo(422);
        assertThat(auditTotal(a)).isEqualTo(audits);
        assertThat(rows("asset_disposals", a) + rows("asset_ownership_versions", a) + rows("asset_capitalizations", a)).isEqualTo(rowsBefore);
    }

    @Test
    void updateArchiveReopenAndTheOptimisticVersion() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Editable", "FAMILY", null);
        long version = assetView(admin, a, asset).get("version").asLong();
        Reply ok = httpPatch(admin, assets(a) + "/" + asset, "{\"version\":" + version + ",\"notes\":\"nota\"}");
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        Reply stale = httpPatch(admin, assets(a) + "/" + asset, "{\"version\":" + version + ",\"notes\":\"otra\"}");
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.code()).isEqualTo("ASSET_VERSION_CONFLICT");
        // archive only when it has no value attributed
        valuationOk(admin, a, asset, "2026-12-01", "1000");
        long v2 = assetView(admin, a, asset).get("version").asLong();
        assertThat(httpPost(admin, assets(a) + "/" + asset + "/archive", "{\"version\":" + v2 + "}").status()).isEqualTo(422);
        long empty = asset(admin, a, "Vacio", "FAMILY", null);
        long ev = assetView(admin, a, empty).get("version").asLong();
        Reply archived = httpPost(admin, assets(a) + "/" + empty + "/archive", "{\"version\":" + ev + "}");
        assertThat(archived.status()).as(archived.body().toString()).isEqualTo(200);
        assertThat(archived.body().get("asset").get("state").asText()).isEqualTo("ARCHIVED");
        assertThat(valuation(admin, a, empty, "2026-12-02", "1").code()).isEqualTo("ASSET_NOT_ACTIVE");
        Reply reopened = httpPost(admin, assets(a) + "/" + empty + "/reopen", "{\"version\":" + (ev + 1) + "}");
        assertThat(reopened.status()).as(reopened.body().toString()).isEqualTo(200);
        assertThat(reopened.body().get("asset").get("state").asText()).isEqualTo("ACTIVE");
        // names are unique among live assets, case-insensitively
        String existing = assetView(admin, a, asset).get("name").asText();
        assertThat(newAsset(admin, a, existing.toUpperCase(), "OTHER", "FAMILY", ",\"ownershipEffectiveFrom\":\"2026-01-01\"").code()).isEqualTo("ASSET_NAME_EXISTS");
    }

    @Test
    void recordsAreImmutableAtTheDatabaseLevel() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Inmutable", "FAMILY", null);
        long valuation = valuationOk(admin, a, asset, "2026-12-01", "1000");
        long expense = exp(b, 1000, "2026-12-10");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", expense, "500");
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_valuations SET amount = 5 WHERE id = ?", valuation)).hasMessageContaining("trg_asset_records_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM asset_valuations WHERE id = ?", valuation)).hasMessageContaining("trg_asset_records_immutable");
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_capitalizations SET amount = 1 WHERE asset_id = ?", asset)).hasMessageContaining("trg_asset_records_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM asset_ownership_versions WHERE asset_id = ?", asset)).hasMessageContaining("trg_asset_records_immutable");
        long income = inc(b, 300, "2026-12-11");
        disposeOk(admin, a, asset, "2026-12-12", "10", "[" + income(income, "300") + "]");
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_disposal_incomes SET amount = 1 WHERE account_id = ?", a)).hasMessageContaining("trg_asset_disposal_incomes_immutable");
        assertThatThrownBy(() -> jdbc.update("UPDATE asset_disposals SET proceeds_amount = 1 WHERE account_id = ?", a)).hasMessageContaining("trg_asset_records_immutable");
    }
}
