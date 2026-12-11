package com.easyfinance.periods;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** COR-04B authorization with REAL JWT: 401 / 403 / 404 / cross-account isolation / archived account. */
class BudgetPeriodAdaptationSecurityIT extends BudgetAdaptationITSupport {

    private int rawPreview(long accountId, String header) throws Exception {
        var req = get(base(accountId) + "/preview");
        if (header != null) {
            req = req.header("Authorization", header);
        }
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    private int rawApply(long accountId, String header, String hash) throws Exception {
        var req = post(base(accountId) + "/apply").contentType("application/json").content("{\"planHash\":\"" + hash + "\"}");
        if (header != null) {
            req = req.header("Authorization", header);
        }
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    @Test
    void withoutOrWithInvalidTokenIs401AndNothingChanges() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<Long, String> before = periods(fx.accountId());
        List<String> headers = List.of("Bearer ", "Bearer not-a-jwt", "Basic abc", "Bearer " + forgedToken(fx.admin()), "Bearer " + expiredToken(fx.admin()), "Bearer " + fx.admin().token() + "x");
        assertThat(rawPreview(fx.accountId(), null)).isEqualTo(401);
        assertThat(rawApply(fx.accountId(), null, hash)).isEqualTo(401);
        for (String header : headers) {
            assertThat(rawPreview(fx.accountId(), header)).as(header).isEqualTo(401);
            assertThat(rawApply(fx.accountId(), header, hash)).as(header).isEqualTo(401);
        }
        assertThat(periods(fx.accountId())).isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();
    }

    @Test
    void memberIs403OnBothEndpointsAndCannotWrite() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<Long, String> before = periods(fx.accountId());
        Reply p = preview(fx.member(), fx.accountId());
        assertThat(p.status()).isEqualTo(403);
        assertThat(p.code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        Reply a = apply(fx.member(), fx.accountId(), hash);
        assertThat(a.status()).isEqualTo(403);
        assertThat(a.code()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(periods(fx.accountId())).isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isZero();
    }

    @Test
    void nonMemberAndAdministratorOfAnotherAccountGet404AndCannotSeeOrModify() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        // the other account has its own budgets and validity: its admin (outsider of fx.accountId) works on his own data only
        Seed otherSeed = seed(fx.otherAccountId(), fx.outsider().participantId(), YearMonth.of(2026, 11), YearMonth.of(2027, 3));
        assertThat(putJson(fx.outsider(), "/api/v1/accounts/" + fx.otherAccountId() + "/period-config", "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}").status()).isEqualTo(200);
        String hashA = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<Long, String> beforeA = periods(fx.accountId());
        Map<Long, String> beforeB = periods(fx.otherAccountId());

        Reply p = preview(fx.outsider(), fx.accountId());
        assertThat(p.status()).isEqualTo(404);
        assertThat(p.code()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(p.body().toString()).as("no budget data leaks").doesNotContain("planHash").doesNotContain("items");
        assertThat(apply(fx.outsider(), fx.accountId(), hashA).status()).isEqualTo(404);
        assertThat(preview(fx.admin(), 999_999_999L).status()).isEqualTo(404);
        assertThat(periods(fx.accountId())).isEqualTo(beforeA);

        // the admin of B can adapt B only; A's hash is not valid for B (account is part of the hash): stale, and nothing of A or B moves
        Reply cross = apply(fx.outsider(), fx.otherAccountId(), hashA);
        assertThat(cross.status()).isEqualTo(409);
        assertThat(cross.code()).isEqualTo("BUDGET_ADAPTATION_PLAN_STALE");
        assertThat(periods(fx.accountId())).isEqualTo(beforeA);
        assertThat(periods(fx.otherAccountId())).isEqualTo(beforeB);
        // and the A admin cannot touch B
        assertThat(preview(fx.admin(), fx.otherAccountId()).status()).isEqualTo(404);
        assertThat(apply(fx.admin(), fx.otherAccountId(), "0".repeat(64)).status()).isEqualTo(404);

        // each applies its own, and the other account is left exactly as it was
        Map<String, String> fingerprintA = fingerprint(fx.accountId());
        JsonNode planB = preview(fx.outsider(), fx.otherAccountId()).body();
        assertThat(planB.get("summary").get("adapt").asInt()).isEqualTo(4);
        assertThat(apply(fx.outsider(), fx.otherAccountId(), planB.get("planHash").asText()).body().get("status").asText()).isEqualTo("APPLIED");
        assertThat(periods(fx.accountId())).isEqualTo(beforeA);
        assertThat(fingerprint(fx.accountId())).isEqualTo(fingerprintA);
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(appliedRows(fx.otherAccountId())).isEqualTo(1);
        assertThat(otherSeed.budgetIds()).hasSize(5);
    }

    @Test
    void archivedAccountIs403() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<Long, String> before = periods(fx.accountId());
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", fx.accountId());
        Reply p = preview(fx.admin(), fx.accountId());
        assertThat(p.status()).isEqualTo(403);
        assertThat(p.code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        Reply a = apply(fx.admin(), fx.accountId(), hash);
        assertThat(a.status()).isEqualTo(403);
        assertThat(a.code()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(periods(fx.accountId())).isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();
    }
}
