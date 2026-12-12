package com.easyfinance.liquidity;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** EF-08 security with REAL JWT: 401, ADMIN/MEMBER permissions, non member 404, isolation between accounts (composite FKs, no leak), archived account. */
class LiquiditySecurityIT extends LiquidityITSupport {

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
        String base = api(fx.accountId());
        assertThat(status("GET", base + "/financial-accounts", null, null)).isEqualTo(401);
        assertThat(status("GET", base + "/liquidity", null, null)).isEqualTo(401);
        assertThat(status("POST", base + "/transfers", null, "{}")).isEqualTo(401);
        assertThat(status("GET", base + "/financial-accounts", expiredToken(fx.admin()), null)).isEqualTo(401);
        assertThat(status("GET", base + "/financial-accounts", forgedToken(fx.admin()), null)).isEqualTo(401);
        assertThat(status("POST", base + "/transfers", forgedToken(fx.admin()), "{}")).isEqualTo(401);
    }

    @Test
    void memberReadsButOnlyAdminConfigures() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor m = fx.member();
        // reads: any active member
        assertThat(httpGet(m, api(a) + "/financial-accounts").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/financial-accounts/" + e.bank() + "/balance").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/financial-accounts/" + e.bank() + "/movements").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/liquidity").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/liquidity/data-quality").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/transfers").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/financial-accounts/" + e.bank() + "/reconciliations").status()).isEqualTo(200);
        assertThat(httpGet(m, api(a) + "/payment-methods/" + e.legacy().pmDebit() + "/financial-account/history").status()).isEqualTo(200);
        // writes: ACCOUNT_ADMIN_REQUIRED
        assertThat(httpPost(m, api(a) + "/financial-accounts", "{\"name\":\"X\",\"kind\":\"CASH\"}").code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(httpPatch(m, api(a) + "/financial-accounts/" + e.bank(), "{\"name\":\"Y\"}").code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(opening(m, a, e.bank(), "2026-12-14", "1").code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(link(m, a, e.legacy().pmDebit(), e.bank(), null).code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(httpPost(m, api(a) + "/financial-accounts/" + e.bank() + "/reconciliations/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1}").code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(httpPost(m, api(a) + "/financial-accounts/" + e.bank() + "/reconciliations", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1,\"idempotencyKey\":\"abcdefgh12\",\"planHash\":\"x\"}").code())
                .isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        // nothing changed
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_accounts WHERE account_id = ?", Integer.class, a)).isEqualTo(3);
    }

    @Test
    void memberTransfersOnlyBetweenAccountsItOwns() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor m = fx.member();
        // admin-owned bank -> shared cash: the member owns neither
        assertThat(transfer(m, a, e.bank(), e.cash(), "1000", "2026-12-18").code()).isEqualTo("TRANSFER_NOT_ALLOWED");
        long mine1 = financialAccount(fx.admin(), a, "Mine1 " + System.nanoTime(), "BANK_ACCOUNT", m.participantId());
        long mine2 = financialAccount(fx.admin(), a, "Mine2 " + System.nanoTime(), "CASH", m.participantId());
        assertThat(opening(fx.admin(), a, mine1, "2026-12-14", "10000").status()).isEqualTo(200);
        assertThat(opening(fx.admin(), a, mine2, "2026-12-14", "0").status()).isEqualTo(200);
        Reply ok = transfer(m, a, mine1, mine2, "1000", "2026-12-18");
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
        // mixed ownership still refused; cancelling someone else's transfer too
        assertThat(transfer(m, a, mine1, e.bank(), "1000", "2026-12-18").code()).isEqualTo("TRANSFER_NOT_ALLOWED");
        Reply adminTransfer = transfer(fx.admin(), a, e.bank(), e.cash(), "1000", "2026-12-18");
        assertThat(httpPost(m, api(a) + "/transfers/" + adminTransfer.body().get("id").asLong() + "/cancel", "{\"reason\":\"not mine\"}").code()).isEqualTo("TRANSFER_CANCEL_NOT_ALLOWED");
        assertThat(httpPost(m, api(a) + "/transfers/" + ok.body().get("id").asLong() + "/cancel", "{\"reason\":\"mine\"}").status()).isEqualTo(200);
    }

    @Test
    void nonMemberSeesNothingAndOtherAccountsAreIsolated() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor outsider = fx.outsider(); // ADMIN of account B only
        long b = fx.otherAccountId();
        for (String path : new String[]{"/financial-accounts", "/financial-accounts/" + e.bank(), "/financial-accounts/" + e.bank() + "/balance", "/financial-accounts/" + e.bank() + "/movements",
                "/liquidity", "/liquidity/data-quality", "/transfers", "/financial-accounts/" + e.bank() + "/reconciliations"}) {
            Reply r = httpGet(outsider, api(a) + path);
            assertThat(r.status()).as(path).isEqualTo(404);
            assertThat(r.code()).as(path).isEqualTo("ACCOUNT_NOT_FOUND");
        }
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM financial_accounts", Integer.class);
        assertThat(httpPost(outsider, api(a) + "/financial-accounts", "{\"name\":\"Evil\",\"kind\":\"CASH\"}").code()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(opening(outsider, a, e.bank(), "2026-12-14", "1").code()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(transfer(outsider, a, e.bank(), e.cash(), "1", "2026-12-18").code()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_accounts", Integer.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_account_opening_balances WHERE financial_account_id = ? AND status = 'ACTIVE'", Integer.class, e.bank())).isEqualTo(1);

        // account B's admin using A's ids through B's own path: not found, no leak
        long bBank = financialAccount(outsider, b, "B bank " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(httpGet(outsider, api(b) + "/financial-accounts/" + e.bank()).code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        assertThat(httpGet(outsider, api(b) + "/financial-accounts/" + e.bank() + "/balance").code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        assertThat(opening(outsider, b, e.bank(), "2026-12-14", "1").code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        assertThat(httpPatch(outsider, api(b) + "/financial-accounts/" + e.bank(), "{\"name\":\"stolen\"}").code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        assertThat(opening(outsider, b, bBank, "2026-12-14", "0").status()).isEqualTo(200);
        assertThat(transfer(outsider, b, bBank, e.cash(), "1", "2026-12-18").code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        long bMethod = method(b, "BANK_ACCOUNT");
        assertThat(link(outsider, b, bMethod, e.bank(), null).code()).isEqualTo("FINANCIAL_ACCOUNT_NOT_FOUND");
        assertThat(link(outsider, b, e.legacy().pmDebit(), bBank, null).code()).isEqualTo("PAYMENT_METHOD_NOT_FOUND");
        assertThat(httpPost(outsider, api(b) + "/transfers/999999/cancel", "{\"reason\":\"x\"}").code()).isEqualTo("TRANSFER_NOT_FOUND");
        long transferOfA = jdbc.queryForObject("SELECT MIN(id) FROM account_transfers WHERE account_id = ?", Long.class, a);
        assertThat(httpPost(outsider, api(b) + "/transfers/" + transferOfA + "/cancel", "{\"reason\":\"x\"}").code()).isEqualTo("TRANSFER_NOT_FOUND");
        String recBase = api(a) + "/financial-accounts/" + e.bank() + "/reconciliations";
        Reply preview = httpPost(fx.admin(), recBase + "/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1}");
        Reply rec = httpPost(fx.admin(), recBase, "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1,\"idempotencyKey\":\"iso-rec-0001\",\"planHash\":\"" + preview.body().get("planHash").asText() + "\"}");
        assertThat(rec.status()).isEqualTo(201);
        long recId = rec.body().get("id").asLong();
        assertThat(httpPost(outsider, api(b) + "/financial-accounts/" + bBank + "/reconciliations/" + recId + "/explain", "{\"causeCode\":\"OTHER\",\"note\":\"x\"}").code()).isEqualTo("RECONCILIATION_NOT_FOUND");
        assertThat(httpPost(outsider, api(b) + "/financial-accounts/" + bBank + "/reconciliations/" + recId + "/cancel", "{}").code()).isEqualTo("RECONCILIATION_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT status FROM balance_reconciliations WHERE id = ?", String.class, recId)).isEqualTo("DIFFERENCE_OPEN");
        // an income of B cannot point at A's financial account (service rule) nor can the schema be tricked (composite FKs)
        long bCat = category(b, "INCOME");
        assertThat(httpPost(outsider, api(b) + "/incomes", "{\"categoryId\":" + bCat + ",\"description\":\"x\",\"amount\":10,\"incomeDate\":\"2026-12-18\",\"financialAccountId\":" + e.bank() + "}").code())
                .isEqualTo("INCOME_DESTINATION_NOT_FOUND");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO account_transfers (account_id, from_financial_account_id, to_financial_account_id, amount, transfer_date, transfer_kind, idempotency_key, request_hash) "
                        + "VALUES (?,?,?,1,'2026-12-18','ASSET_TRANSFER','crossaccount1','h')", b, bBank, e.cash())).hasMessageContaining("fk_account_transfers_to");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE account_id = ? AND id = ?", e.bank(), b,
                jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? LIMIT 1", Long.class, b))).isInstanceOf(Exception.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from) VALUES (?,?,?,'2026-12-18')",
                b, bMethod, e.bank())).hasMessageContaining("fk_pm_links_financial_account");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update("INSERT INTO financial_account_opening_balances (account_id, financial_account_id, balance_date, amount, idempotency_key, request_hash) VALUES (?,?,'2026-12-14',1,'cross-open-1','h')",
                b, e.bank())).hasMessageContaining("fk_opening_balances_financial_account");
    }

    @Test
    void archivedAccountRejectsWritesButAllowsReads() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", a);
        assertThat(httpPost(fx.admin(), api(a) + "/financial-accounts", "{\"name\":\"Late\",\"kind\":\"CASH\"}").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpPost(fx.admin(), api(a) + "/financial-accounts", "{\"name\":\"Late\",\"kind\":\"CASH\"}").status()).isEqualTo(403);
        assertThat(opening(fx.admin(), a, e.bank(), "2026-12-14", "5").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "1", "2026-12-18").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(link(fx.admin(), a, e.legacy().pmDebit(), e.bank(), null).code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpPost(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/reconciliations/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1}").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpGet(fx.admin(), api(a) + "/liquidity").status()).isEqualTo(200);
        assertThat(httpGet(fx.member(), api(a) + "/financial-accounts").status()).isEqualTo(200);
    }

    @Test
    void memberIncomeDestinationOnlyInOwnFinancialAccounts() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor m = fx.member();
        long mine = financialAccount(fx.admin(), a, "MineInc " + System.nanoTime(), "BANK_ACCOUNT", m.participantId());
        assertThat(opening(fx.admin(), a, mine, "2026-12-14", "0").status()).isEqualTo(200);
        long other = financialAccount(fx.admin(), a, "OtherInc " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        assertThat(opening(fx.admin(), a, other, "2026-12-14", "0").status()).isEqualTo(200);
        long shared = financialAccount(fx.admin(), a, "SharedInc " + System.nanoTime(), "CASH", null);
        assertThat(opening(fx.admin(), a, shared, "2026-12-14", "0").status()).isEqualTo(200);
        String body = "{\"categoryId\":" + e.legacy().incCat() + ",\"description\":\"Pay\",\"amount\":5000,\"incomeDate\":\"2026-12-18\",\"financialAccountId\":";
        long incomes = jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ?", Long.class, a);
        int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, a);

        Reply foreign = httpPost(m, api(a) + "/incomes", body + other + "}");
        assertThat(foreign.status()).isEqualTo(403);
        assertThat(foreign.code()).isEqualTo("INCOME_DESTINATION_NOT_ALLOWED");
        Reply sharedReply = httpPost(m, api(a) + "/incomes", body + shared + "}");
        assertThat(sharedReply.status()).isEqualTo(403);
        assertThat(sharedReply.code()).isEqualTo("INCOME_DESTINATION_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ?", Long.class, a)).isEqualTo(incomes);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, a)).isEqualTo(audits);
        assertThat(balanceOf(fx.admin(), a, other, null)).isEqualByComparingTo("0");

        Reply own = httpPost(m, api(a) + "/incomes", body + mine + "}");
        assertThat(own.status()).as(own.body().toString()).isEqualTo(201);
        assertThat(balanceOf(fx.admin(), a, mine, null)).isEqualByComparingTo("5000");
        // legacy behavior: no destination, still allowed
        assertThat(httpPost(m, api(a) + "/incomes", "{\"categoryId\":" + e.legacy().incCat() + ",\"description\":\"Plain\",\"amount\":1,\"incomeDate\":\"2026-12-18\"}").status()).isEqualTo(201);

        // update: changing the destination to a foreign account is refused and nothing changes; keeping the own one works
        long id = own.body().get("id").asLong();
        String upd = "{\"categoryId\":" + e.legacy().incCat() + ",\"description\":\"Pay\",\"amount\":6000,\"incomeDate\":\"2026-12-18\",\"financialAccountId\":";
        Reply moved = httpPut(m, api(a) + "/incomes/" + id, upd + other + "}");
        assertThat(moved.status()).isEqualTo(403);
        assertThat(moved.code()).isEqualTo("INCOME_DESTINATION_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT financial_account_id FROM incomes WHERE id = ?", Long.class, id)).isEqualTo(mine);
        assertThat(jdbc.queryForObject("SELECT amount FROM incomes WHERE id = ?", java.math.BigDecimal.class, id)).isEqualByComparingTo("5000");
        assertThat(httpPut(m, api(a) + "/incomes/" + id, upd + mine + "}").status()).isEqualTo(200);

        // ADMIN: any destination
        assertThat(httpPost(fx.admin(), api(a) + "/incomes", body + other + "}").status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), api(a) + "/incomes", body + shared + "}").status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), api(a) + "/incomes", body + mine + "}").status()).isEqualTo(201);
    }
}
