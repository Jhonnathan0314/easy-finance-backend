package com.easyfinance.funds;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** EF-10 security with REAL JWT: 401, 404 for non members and other accounts (no leak), ADMIN vs MEMBER matrix, privacy of the individual funds, financial account ownership, archived account. */
class FundsSecurityIT extends FundsITSupport {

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
        String base = funds(fx.accountId());
        for (String token : new String[]{null, expiredToken(fx.admin()), forgedToken(fx.admin())}) {
            assertThat(status("GET", base, token, null)).isEqualTo(401);
            assertThat(status("GET", base + "/availability", token, null)).isEqualTo(401);
            assertThat(status("GET", base + "/summary", token, null)).isEqualTo(401);
            assertThat(status("GET", base + "/1", token, null)).isEqualTo(401);
            assertThat(status("POST", base, token, "{}")).isEqualTo(401);
            assertThat(status("POST", base + "/1/movements", token, "{}")).isEqualTo(401);
            assertThat(status("POST", base + "/1/renew", token, "{}")).isEqualTo(401);
            assertThat(status("GET", api(fx.accountId()) + "/expenses/1/fund-coverage", token, null)).isEqualTo(401);
        }
    }

    @Test
    void nonMembersAndOtherAccountsSeeNothing() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Privado", "CONTINGENCY", "FAMILY", null);
        long m = ok(mv(fx.admin(), a, f, "CONTRIBUTION", "100", "2026-12-10", null));
        Actor outsider = fx.outsider();                               // admin of ANOTHER account
        assertThat(httpGet(outsider, funds(a)).status()).isEqualTo(404);
        assertThat(httpGet(outsider, funds(a) + "/" + f).status()).isEqualTo(404);
        assertThat(httpGet(outsider, funds(a) + "/availability").status()).isEqualTo(404);
        assertThat(mv(outsider, a, f, "CONTRIBUTION", "1", "2026-12-10", null).status()).isEqualTo(404);
        assertThat(newFund(outsider, a, "X", "CONTINGENCY", "FAMILY", null).status()).isEqualTo(404);
        // the fund of A through the URL of B: not found, never leaked
        long b = fx.otherAccountId();
        assertThat(httpGet(outsider, funds(b) + "/" + f).code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(outsider, funds(b)).body().size()).isZero();
        assertThat(mv(outsider, b, f, "CONTRIBUTION", "1", "2026-12-10", null).code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(cancel(outsider, b, f, m, "x").code()).isEqualTo("FUND_NOT_FOUND");
        // records of another account cannot be referenced (composite scope)
        long fb = fund(outsider, b, "Mio", "CONTINGENCY", "FAMILY", null);
        ok(mv(outsider, b, fb, "OPENING_BALANCE", "1000", "2026-12-01", null));
        long expenseOfA = expense(a, category(a, "EXPENSE"), method(a, "CASH"), fx.admin().participantId(), 500, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        assertThat(mv(outsider, b, fb, "UTILIZATION", "10", "2026-12-19", ",\"expenseId\":" + expenseOfA).code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
        assertThat(httpGet(outsider, api(b) + "/expenses/" + expenseOfA + "/fund-coverage").code()).isEqualTo("EXPENSE_NOT_FOUND");
    }

    @Test
    void memberPermissionsAndPrivacyOfIndividualFunds() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        Actor member = fx.member();
        long family = fund(admin, a, "Familiar", "CONTINGENCY", "FAMILY", ",\"targetAmount\":1000");
        long adminOwn = fund(admin, a, "Del admin", "CONTINGENCY", "INDIVIDUAL", null);
        ok(mv(admin, a, adminOwn, "OPENING_BALANCE", "777", "2026-12-01", null));
        ok(mv(admin, a, family, "OPENING_BALANCE", "500", "2026-12-01", null));

        // creating: a member creates ITS individual funds only (never family, never somebody else's)
        assertThat(newFund(member, a, "FamM", "CONTINGENCY", "FAMILY", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(newFund(member, a, "ParaAdmin", "CONTINGENCY", "INDIVIDUAL", ",\"ownerParticipantId\":" + admin.participantId()).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        long mine = fund(member, a, "Mio", "CONTINGENCY", "INDIVIDUAL", ",\"targetAmount\":5000");
        assertThat(httpGet(member, funds(a) + "/" + mine).body().get("ownerParticipantId").asLong()).isEqualTo(member.participantId());
        // the administrator creates for a member and operates its fund
        long forMember = fund(admin, a, "Para miembro", "CONTINGENCY", "INDIVIDUAL", ",\"ownerParticipantId\":" + member.participantId());
        assertThat(mv(admin, a, forMember, "OPENING_BALANCE", "10", "2026-12-01", null).status()).isEqualTo(201);

        // movements in a family fund: only contributions (own), never withdrawals, utilizations or a declared opening
        long mc = ok(mv(member, a, family, "CONTRIBUTION", "50", "2026-12-10", null));
        assertThat(mv(member, a, family, "WITHDRAWAL", "1", "2026-12-10", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(mv(member, a, family, "UTILIZATION", "1", "2026-12-10", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(mv(member, a, family, "OPENING_BALANCE", "1", "2026-12-10", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(mv(member, a, family, "CONTRIBUTION", "1", "2026-12-10", ",\"participantId\":" + admin.participantId()).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        // a member cancels only ITS contributions
        long adminContribution = ok(mv(admin, a, family, "CONTRIBUTION", "5", "2026-12-10", null));
        assertThat(cancel(member, a, family, adminContribution, "no").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(cancel(member, a, family, mc, "mio").status()).isEqualTo(200);
        // a member manages ITS individual fund completely, never a family fund
        long version = httpGet(member, funds(a) + "/" + family).body().get("version").asLong();
        assertThat(httpPatch(member, funds(a) + "/" + family, "{\"version\":" + version + ",\"name\":\"x\"}").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(httpPost(member, funds(a) + "/" + family + "/close", "{}").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(httpPost(member, funds(a) + "/" + family + "/renew", "{\"targetAmount\":10,\"targetDate\":\"2027-05-01\",\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        ok(mv(member, a, mine, "OPENING_BALANCE", "1000", "2026-12-01", null));
        ok(mv(member, a, mine, "WITHDRAWAL", "100", "2026-12-02", null));
        assertThat(httpPost(member, funds(a) + "/" + mine + "/renew", "{\"targetAmount\":9000,\"targetDate\":\"2027-05-01\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);

        // privacy: the administrator's individual fund is invisible for the member in every endpoint; the family fund and its own are visible
        JsonNode list = httpGet(member, funds(a)).body();
        assertThat(list.size()).isEqualTo(3);                                              // familiar, mio, para miembro
        assertThat(list.toString()).doesNotContain("Del admin");
        for (JsonNode fundNode : list) {                                                    // by id and amount fields (not by numeric substring: ids / timestamps can contain "777")
            assertThat(fundNode.get("id").asLong()).isNotEqualTo(adminOwn);
            assertThat(bd(fundNode.get("balance"))).isNotEqualByComparingTo("777");
        }
        assertThat(httpGet(member, funds(a) + "/" + adminOwn).code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(member, funds(a) + "/" + adminOwn + "/movements").code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(member, funds(a) + "/" + adminOwn + "/target-history").code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(mv(member, a, adminOwn, "CONTRIBUTION", "1", "2026-12-10", null).code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(member, funds(a) + "/summary").body().toString()).doesNotContain("Del admin");
        JsonNode av = availability(member, a, null).body();
        assertThat(av.toString()).doesNotContain("Del admin");
        assertThat(bd(av.get("individualReservedAggregate"))).isEqualByComparingTo("777");   // aggregate only: amount, no name, no fund id (documented limit: one foreign fund = its balance)
        assertThat(httpGet(admin, funds(a)).body().size()).isEqualTo(4);
        // the expense coverage hides the administrator's individual fund
        long expense = expense(a, category(a, "EXPENSE"), method(a, "CASH"), admin.participantId(), 1000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        ok(mv(admin, a, adminOwn, "UTILIZATION", "100", "2026-12-19", ",\"expenseId\":" + expense));
        ok(mv(admin, a, family, "UTILIZATION", "200", "2026-12-19", ",\"expenseId\":" + expense));
        JsonNode coverage = httpGet(member, api(a) + "/expenses/" + expense + "/fund-coverage").body();
        assertThat(bd(coverage.get("covered"))).isEqualByComparingTo("300");
        assertThat(bd(coverage.get("hiddenCovered"))).isEqualByComparingTo("100");
        assertThat(coverage.get("funds").size()).isEqualTo(1);
        assertThat(coverage.toString()).doesNotContain("Del admin");
    }

    @Test
    void financialAccountOwnershipIsRequiredForDedicatedAccountsAndTransferredContributions() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        Actor member = fx.member();
        long mineBank = financialAccount(admin, a, "Mi banco " + System.nanoTime(), "BANK_ACCOUNT", member.participantId());
        assertThat(opening(admin, a, mineBank, "2026-12-14", "50000").status()).isEqualTo(200);
        long familyHeldByAdminBank = fund(admin, a, "Familiar en banco", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.bank());
        long familyHeldByMember = fund(admin, a, "Familiar en cuenta del miembro", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + mineBank);
        // a member cannot hold (or move) a fund in an account it does not own, not even virtually
        assertThat(newFund(member, a, "EnBancoAjeno", "CONTINGENCY", "INDIVIDUAL", ",\"heldFinancialAccountId\":" + e.bank()).code()).isEqualTo("FUND_FINANCIAL_ACCOUNT_NOT_ALLOWED");
        assertThat(mv(member, a, familyHeldByAdminBank, "CONTRIBUTION", "10", "2026-12-10", null).code()).isEqualTo("FUND_FINANCIAL_ACCOUNT_NOT_ALLOWED");
        // ... but can in its own account, including a TRANSFERRED contribution that references a transfer between accounts it owns
        long mineCash = financialAccount(admin, a, "Mi efectivo " + System.nanoTime(), "CASH", member.participantId());
        assertThat(opening(admin, a, mineCash, "2026-12-14", "0").status()).isEqualTo(200);
        long individualHeld = fund(member, a, "Individual en mi cuenta", "CONTINGENCY", "INDIVIDUAL", ",\"heldFinancialAccountId\":" + mineBank);
        long t = transferOk(member, a, mineCash, mineBank, "1", "2026-12-18").body().get("id").asLong();      // 422? cash has 0: transfers do not check balance (EF-08)
        ok(mv(member, a, individualHeld, "CONTRIBUTION", "1", "2026-12-18", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + t));
        ok(mv(member, a, familyHeldByMember, "CONTRIBUTION", "5", "2026-12-18", null));
        // an individual fund can only be held in an account of its owner
        assertThat(newFund(admin, a, "AjenaAlDuenio", "CONTINGENCY", "INDIVIDUAL", ",\"ownerParticipantId\":" + member.participantId() + ",\"heldFinancialAccountId\":" + e.cash()).code())
                .isEqualTo("FUND_HELD_ACCOUNT_OWNER_MISMATCH");
        // the administrator moves any fund
        assertThat(mv(admin, a, familyHeldByAdminBank, "CONTRIBUTION", "10", "2026-12-10", null).status()).isEqualTo(201);
        assertThat(mv(admin, a, individualHeld, "CONTRIBUTION", "10", "2026-12-10", null).status()).isEqualTo(201);
    }

    /** D1 (EF-10 final matrix): in a FAMILY fund a MEMBER only contributes, and only cancels / replaces ITS OWN contributions; everything else stays 403; the balance is never negative. */
    @Test
    void memberCancelsAndReplacesOnlyItsOwnContributionsInFamilyFunds() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        Actor member = fx.member();
        long family = fund(admin, a, "Familiar D1", "CONTINGENCY", "FAMILY", null);
        long own = ok(mv(member, a, family, "CONTRIBUTION", "100", "2026-12-10", null));
        long foreign = ok(mv(admin, a, family, "CONTRIBUTION", "30", "2026-12-10", null));
        long withdrawal = ok(mv(admin, a, family, "WITHDRAWAL", "10", "2026-12-11", null));
        // own contribution: replace (201, links the original) and cancel (200) are allowed
        Reply replaced = replace(member, a, family, own, "CONTRIBUTION", "80", "2026-12-12", null);
        assertThat(replaced.status()).as(replaced.body().toString()).isEqualTo(201);
        long replacement = replaced.body().get("movement").get("id").asLong();
        assertThat(replaced.body().get("movement").get("replacesMovementId").asLong()).isEqualTo(own);
        assertThat(replaced.body().get("movement").get("participantId").asLong()).isEqualTo(member.participantId());
        assertThat(balance(admin, a, family)).isEqualByComparingTo("100");              // 80 + 30 - 10
        // somebody else's contribution, a withdrawal: 403 FUND_OPERATION_NOT_ALLOWED on cancel and replace (nothing written)
        long before = rows("fund_movements", a);
        assertThat(cancel(member, a, family, foreign, "no").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(replace(member, a, family, foreign, "CONTRIBUTION", "1", "2026-12-12", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(cancel(member, a, family, withdrawal, "no").code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(replace(member, a, family, withdrawal, "CONTRIBUTION", "1", "2026-12-12", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        // an own contribution cannot be turned into a withdrawal / utilization / opening, nor attributed to another participant
        assertThat(replace(member, a, family, replacement, "WITHDRAWAL", "1", "2026-12-12", null).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(replace(member, a, family, replacement, "CONTRIBUTION", "1", "2026-12-12", ",\"participantId\":" + admin.participantId()).code()).isEqualTo("FUND_OPERATION_NOT_ALLOWED");
        assertThat(rows("fund_movements", a)).isEqualTo(before);
        // the balance is never negative: the own contribution already spent (withdrawn by the administrator) cannot be cancelled / replaced by a smaller one
        assertThat(mv(admin, a, family, "WITHDRAWAL", "95", "2026-12-13", null).status()).isEqualTo(201);       // balance 5
        Reply cancelSpent = cancel(member, a, family, replacement, "error");
        assertThat(cancelSpent.status()).isEqualTo(422);
        assertThat(cancelSpent.code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(replace(member, a, family, replacement, "CONTRIBUTION", "10", "2026-12-12", null).code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(rows("fund_movements", a)).isEqualTo(before + 1);
        assertThat(dbBalance(family)).isEqualByComparingTo("5");
        // a spent-free own contribution can be cancelled (200) and cancelling again is a 200 replay
        long free = ok(mv(member, a, family, "CONTRIBUTION", "7", "2026-12-14", null));
        assertThat(cancel(member, a, family, free, "mio").status()).isEqualTo(200);
        assertThat(cancel(member, a, family, free, "mio").body().get("replayed").asBoolean()).isTrue();
        // INDIVIDUAL fund of somebody else: 404 (privacy), never 403, for cancel and replace
        long adminOwn = fund(admin, a, "Individual D1", "CONTINGENCY", "INDIVIDUAL", null);
        long m = ok(mv(admin, a, adminOwn, "CONTRIBUTION", "10", "2026-12-10", null));
        assertThat(cancel(member, a, adminOwn, m, "x").code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(replace(member, a, adminOwn, m, "CONTRIBUTION", "1", "2026-12-10", null).code()).isEqualTo("FUND_NOT_FOUND");
        assertThat(httpGet(member, funds(a) + "/" + adminOwn + "/eligible-transfers").code()).isEqualTo("FUND_NOT_FOUND");
        // a closed family fund: nothing can be cancelled or replaced until it is reopened
        assertThat(httpPost(admin, funds(a) + "/" + family + "/close", "{\"reason\":\"fin\",\"confirmReleaseBalance\":true}").status()).isEqualTo(200);
        assertThat(cancel(member, a, family, replacement, "x").code()).isEqualTo("FUND_NOT_ACTIVE");
    }

    @Test
    void archivedAccountRejectsWritesButAllowsReads() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Archivada", "CONTINGENCY", "FAMILY", null);
        ok(mv(fx.admin(), a, f, "OPENING_BALANCE", "100", "2026-12-01", null));
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", a);
        assertThat(mv(fx.admin(), a, f, "CONTRIBUTION", "1", "2026-12-10", null).code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(newFund(fx.admin(), a, "Otra", "CONTINGENCY", "FAMILY", null).code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpPost(fx.admin(), funds(a) + "/" + f + "/close", "{}").code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(httpGet(fx.member(), funds(a) + "/" + f).status()).isEqualTo(200);
        assertThat(availability(fx.member(), a, null).status()).isEqualTo(200);
    }
}
