package com.easyfinance.periods;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** EF-07 endpoints with real JWT: authentication, roles, non-members, archived accounts and isolation between accounts. */
class PeriodsJwtSecurityIT extends PeriodsJwtITSupport {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PUT_BODY = "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}";

    private static String base(long accountId) {
        return "/api/v1/accounts/" + accountId;
    }

    /** Every new/changed read endpoint of EF-07 (path + query). */
    private static List<String> reads(long a) {
        String p = base(a);
        return List.of(
                p + "/period-config",
                p + "/periods/resolve?year=2026&month=11",
                p + "/periods/resolve?date=2026-12-10",
                p + "/periods?count=3",
                p + "/budgets/cycle-adaptation-proposal?cycleStartDay=15&effectiveYear=2027&effectiveMonth=1",
                p + "/analytics/monthly-summary?year=2026&month=11&periodType=FINANCIAL_CYCLE",
                p + "/analytics/monthly-summary?year=2026&month=11&periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15",
                p + "/analytics/budget-summary?year=2026&month=12&periodType=FINANCIAL_CYCLE",
                p + "/analytics/budget-vs-expenses-by-category?year=2026&month=12&periodType=FINANCIAL_CYCLE",
                p + "/analytics/cashflow?from=2026-09-01&to=2026-11-30&groupBy=CYCLE",
                p + "/analytics/cashflow?from=2026-09-01&to=2026-11-30&groupBy=CYCLE&periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15",
                p + "/incomes?year=2026&month=11&periodType=FINANCIAL_CYCLE",
                p + "/budgets/2026/12");
    }

    /** Exports are admin-only by the existing rule (ExportService). */
    private static List<String> exports(long a) {
        return List.of(base(a) + "/exports/incomes?year=2026&month=11&periodType=FINANCIAL_CYCLE",
                base(a) + "/exports/expenses?year=2026&month=11&periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15");
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder req, String bearer) throws Exception {
        if (bearer != null) {
            req = req.header("Authorization", bearer);
        }
        return mvc.perform(req).andReturn().getResponse();
    }

    private MockHttpServletResponse getAs(String path, String bearer) throws Exception {
        return call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path), bearer);
    }

    private MockHttpServletResponse putConfig(long accountId, String body, String bearer) throws Exception {
        return call(put(base(accountId) + "/period-config").contentType(MediaType.APPLICATION_JSON).content(body), bearer);
    }

    private static String code(MockHttpServletResponse r) throws Exception {
        String body = r.getContentAsString();
        if (body.isBlank() || !body.trim().startsWith("{")) {
            return "";
        }
        JsonNode n = JSON.readTree(body);
        return n.hasNonNull("code") ? n.get("code").asText() : "";
    }

    private void budget2026_12(Fx fx) throws Exception {
        assertThat(call(put(base(fx.accountId()) + "/budgets/2026/12").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Dic\",\"status\":\"ACTIVE\"}"), fx.admin().bearer()).getStatus()).isEqualTo(200);
    }

    @Test
    void withoutTokenEveryEndpointIs401() throws Exception {
        Fx fx = fixture();
        for (String path : reads(fx.accountId())) {
            assertThat(getAs(path, null).getStatus()).as(path).isEqualTo(401);
        }
        for (String path : exports(fx.accountId())) {
            assertThat(getAs(path, null).getStatus()).as(path).isEqualTo(401);
        }
        assertThat(putConfig(fx.accountId(), PUT_BODY, null).getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void invalidMalformedForgedAndExpiredTokensAre401() throws Exception {
        Fx fx = fixture();
        List<String> bad = new ArrayList<>(List.of("Bearer not-a-jwt", "Bearer ", "Bearer a.b.c", "Basic " + fx.admin().token(), fx.admin().token(),
                "Bearer " + forgedToken(fx.admin()), "Bearer " + expiredToken(fx.admin()), "Bearer " + fx.admin().token() + "x"));
        for (String header : bad) {
            for (String path : reads(fx.accountId())) {
                assertThat(getAs(path, header).getStatus()).as(header.substring(0, Math.min(25, header.length())) + " " + path).isEqualTo(401);
            }
            assertThat(putConfig(fx.accountId(), PUT_BODY, header).getStatus()).isEqualTo(401);
        }
        // a token of a user that does not exist (valid signature) is rejected too
        Actor ghost = new Actor(987654321L, 987654321L, "ghost@example.com", jwt.issueToken(new com.easyfinance.identity.application.response.AuthenticatedUserResponse(987654321L, 987654321L, "ghost@example.com", "g", java.util.Set.of("USER"))));
        assertThat(getAs(base(fx.accountId()) + "/period-config", ghost.bearer()).getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void adminOfTheAccountSucceedsEverywhere() throws Exception {
        Fx fx = fixture();
        budget2026_12(fx);
        for (String path : reads(fx.accountId())) {
            MockHttpServletResponse r = getAs(path, fx.admin().bearer());
            assertThat(r.getStatus()).as(path + " -> " + r.getContentAsString()).isEqualTo(200);
        }
        for (String path : exports(fx.accountId())) {
            MockHttpServletResponse r = getAs(path, fx.admin().bearer());
            assertThat(r.getStatus()).as(path).isEqualTo(200);
        }
        MockHttpServletResponse put = putConfig(fx.accountId(), PUT_BODY, fx.admin().bearer());
        assertThat(put.getStatus()).isEqualTo(200);
        JsonNode view = JSON.readTree(put.getContentAsString());
        assertThat(view.get("pendingConfig").get("cycleStartDay").asInt()).isEqualTo(15);
        // idempotent
        assertThat(putConfig(fx.accountId(), PUT_BODY, fx.admin().bearer()).getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(1);
        // invalid payloads are 4xx with a code, never 5xx
        assertThat(putConfig(fx.accountId(), "{\"cycleStartDay\":29,\"effectiveYear\":2027,\"effectiveMonth\":2}", fx.admin().bearer()).getStatus()).isBetween(400, 422);
        MockHttpServletResponse past = putConfig(fx.accountId(), "{\"cycleStartDay\":15,\"effectiveYear\":2026,\"effectiveMonth\":12}", fx.admin().bearer());
        assertThat(past.getStatus()).isEqualTo(422);
        assertThat(code(past)).isEqualTo("PERIOD_CONFIG_EFFECTIVE_IN_PAST");
        // resolve reflects the account configuration
        JsonNode jan = JSON.readTree(getAs(base(fx.accountId()) + "/periods/resolve?year=2027&month=1", fx.admin().bearer()).getContentAsString());
        assertThat(jan.get("start").asText()).isEqualTo("2026-12-15");
        assertThat(jan.get("end").asText()).isEqualTo("2027-01-14");
    }

    @Test
    void memberCanReadButNotWrite() throws Exception {
        Fx fx = fixture();
        budget2026_12(fx);
        for (String path : reads(fx.accountId())) {
            MockHttpServletResponse r = getAs(path, fx.member().bearer());
            assertThat(r.getStatus()).as(path + " -> " + r.getContentAsString()).isEqualTo(200);
        }
        for (String path : exports(fx.accountId())) {
            assertThat(getAs(path, fx.member().bearer()).getStatus()).as(path).isEqualTo(403);
        }
        MockHttpServletResponse r = putConfig(fx.accountId(), PUT_BODY, fx.member().bearer());
        assertThat(r.getStatus()).isEqualTo(403);
        assertThat(code(r)).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void nonMemberGets404OnEveryEndpointAndCannotWrite() throws Exception {
        Fx fx = fixture();
        budget2026_12(fx);
        for (String path : reads(fx.accountId())) {
            MockHttpServletResponse r = getAs(path, fx.outsider().bearer());
            assertThat(r.getStatus()).as(path + " -> " + r.getContentAsString()).isEqualTo(404);
            assertThat(code(r)).as(path).isEqualTo("ACCOUNT_NOT_FOUND");
        }
        for (String path : exports(fx.accountId())) {
            assertThat(getAs(path, fx.outsider().bearer()).getStatus()).as(path).isEqualTo(404);
        }
        MockHttpServletResponse r = putConfig(fx.accountId(), PUT_BODY, fx.outsider().bearer());
        assertThat(r.getStatus()).isEqualTo(404);
        assertThat(code(r)).isEqualTo("ACCOUNT_NOT_FOUND");
        // an account that does not exist answers the same as a foreign one (no existence leak)
        assertThat(getAs(base(999999999L) + "/period-config", fx.admin().bearer()).getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void inactiveMembershipIsTreatedAsNonMember() throws Exception {
        Fx fx = fixture();
        jdbc.update("UPDATE account_participants SET status = 'INACTIVE' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.member().participantId());
        assertThat(getAs(base(fx.accountId()) + "/period-config", fx.member().bearer()).getStatus()).isEqualTo(404);
    }

    @Test
    void archivedAccountKeepsReadsButRejectsWrites() throws Exception {
        Fx fx = fixture();
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", fx.accountId());
        // existing rule: active membership is enough to read; writes need an ACTIVE account
        assertThat(getAs(base(fx.accountId()) + "/period-config", fx.admin().bearer()).getStatus()).isEqualTo(200);
        MockHttpServletResponse r = putConfig(fx.accountId(), PUT_BODY, fx.admin().bearer());
        assertThat(r.getStatus()).isEqualTo(403);
        assertThat(code(r)).isEqualTo("ACCOUNT_NOT_ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void accountsAreIsolatedFromEachOther() throws Exception {
        Fx fx = fixture();
        // the outsider is admin of B only; configure A (day 15 from 2027-01) and B (day 20 from 2027-02)
        assertThat(putConfig(fx.accountId(), PUT_BODY, fx.admin().bearer()).getStatus()).isEqualTo(200);
        assertThat(putConfig(fx.otherAccountId(), "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":2}", fx.outsider().bearer()).getStatus()).isEqualTo(200);

        JsonNode cfgA = JSON.readTree(getAs(base(fx.accountId()) + "/period-config", fx.admin().bearer()).getContentAsString());
        JsonNode cfgB = JSON.readTree(getAs(base(fx.otherAccountId()) + "/period-config", fx.outsider().bearer()).getContentAsString());
        assertThat(cfgA.get("pendingConfig").get("cycleStartDay").asInt()).isEqualTo(15);
        assertThat(cfgA.get("pendingConfig").get("effectiveMonth").asInt()).isEqualTo(1);
        assertThat(cfgB.get("pendingConfig").get("cycleStartDay").asInt()).isEqualTo(20);
        assertThat(cfgB.get("pendingConfig").get("effectiveMonth").asInt()).isEqualTo(2);

        // resolve always uses the accountId of the route
        JsonNode janA = JSON.readTree(getAs(base(fx.accountId()) + "/periods/resolve?year=2027&month=1", fx.admin().bearer()).getContentAsString());
        JsonNode janB = JSON.readTree(getAs(base(fx.otherAccountId()) + "/periods/resolve?year=2027&month=1", fx.outsider().bearer()).getContentAsString());
        assertThat(janA.get("start").asText()).isEqualTo("2026-12-15");
        assertThat(janB.get("start").asText()).isEqualTo("2027-01-01");
        assertThat(janB.get("end").asText()).isEqualTo("2027-01-19"); // transition of B: day 20 starts at label 2027-02
        JsonNode febB = JSON.readTree(getAs(base(fx.otherAccountId()) + "/periods/resolve?year=2027&month=2", fx.outsider().bearer()).getContentAsString());
        assertThat(febB.get("start").asText()).isEqualTo("2027-01-20");

        // admin of A cannot read or change B (and vice versa); B stays untouched
        for (String path : reads(fx.otherAccountId())) {
            assertThat(getAs(path, fx.admin().bearer()).getStatus()).as("A admin on B: " + path).isEqualTo(404);
        }
        for (String path : reads(fx.accountId())) {
            assertThat(getAs(path, fx.outsider().bearer()).getStatus()).as("B admin on A: " + path).isEqualTo(404);
        }
        assertThat(putConfig(fx.otherAccountId(), "{\"cycleStartDay\":5,\"effectiveYear\":2027,\"effectiveMonth\":3}", fx.admin().bearer()).getStatus()).isEqualTo(404);
        assertThat(putConfig(fx.accountId(), "{\"cycleStartDay\":5,\"effectiveYear\":2027,\"effectiveMonth\":3}", fx.outsider().bearer()).getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForList("SELECT cycle_start_day, effective_year, effective_month FROM account_period_configs WHERE account_id = ?", fx.otherAccountId()))
                .singleElement().satisfies(row -> assertThat(row.get("cycle_start_day")).isEqualTo(20));
        assertThat(jdbc.queryForList("SELECT cycle_start_day FROM account_period_configs WHERE account_id = ?", fx.accountId())).singleElement()
                .satisfies(row -> assertThat(row.get("cycle_start_day")).isEqualTo(15));

        // budgets of B are neither readable nor creatable by the admin of A; adaptation proposal likewise
        assertThat(call(put(base(fx.otherAccountId()) + "/budgets/2027/3").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\",\"status\":\"ACTIVE\"}"), fx.admin().bearer()).getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, fx.otherAccountId())).isZero();
        // cycle analytics of B with the token of A (and the reverse) are refused
        String cycleAnalytics = "/analytics/cashflow?from=2026-09-01&to=2027-03-31&groupBy=CYCLE";
        assertThat(getAs(base(fx.otherAccountId()) + cycleAnalytics, fx.admin().bearer()).getStatus()).isEqualTo(404);
        assertThat(getAs(base(fx.accountId()) + cycleAnalytics, fx.outsider().bearer()).getStatus()).isEqualTo(404);
    }

    @Test
    void oneUserAdminOfTwoAccountsGetsEachAccountsOwnConfiguration() throws Exception {
        Actor user = actor("multi");
        long a = account("EF07 multi A " + System.nanoTime(), "ACTIVE");
        long b = account("EF07 multi B " + System.nanoTime(), "ACTIVE");
        join(a, user, "ACCOUNT_ADMIN");
        join(b, user, "ACCOUNT_ADMIN");
        assertThat(putConfig(a, PUT_BODY, user.bearer()).getStatus()).isEqualTo(200);
        // B has no configuration: calendar, even though the same token configured A
        JsonNode cfgB = JSON.readTree(getAs(base(b) + "/period-config", user.bearer()).getContentAsString());
        assertThat(cfgB.get("mode").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(cfgB.hasNonNull("pendingConfig")).isFalse();
        JsonNode janB = JSON.readTree(getAs(base(b) + "/periods/resolve?year=2027&month=1", user.bearer()).getContentAsString());
        assertThat(janB.get("start").asText()).isEqualTo("2027-01-01");
        JsonNode janA = JSON.readTree(getAs(base(a) + "/periods/resolve?year=2027&month=1", user.bearer()).getContentAsString());
        assertThat(janA.get("start").asText()).isEqualTo("2026-12-15");
        // cycle cashflow of each account uses its own configuration
        long ca = category(a, "INCOME");
        long cb = category(b, "INCOME");
        income(a, ca, user.participantId(), 100, "2026-12-20");
        income(b, cb, user.participantId(), 700, "2026-12-20");
        JsonNode cfA = JSON.readTree(getAs(base(a) + "/analytics/cashflow?from=2026-12-15&to=2027-01-14&groupBy=CYCLE", user.bearer()).getContentAsString());
        JsonNode cfB = JSON.readTree(getAs(base(b) + "/analytics/cashflow?from=2026-12-15&to=2027-01-14&groupBy=CYCLE", user.bearer()).getContentAsString());
        assertThat(cfA.toString()).contains("2026-12-15").doesNotContain("700");
        assertThat(cfB.toString()).contains("700").doesNotContain("\"periodStart\":\"2026-12-15\",\"periodEnd\":\"2027-01-14\"");
    }

    @Test
    void cycleExportsCarryTheCycleRangeInTheFileName() throws Exception {
        Fx fx = fixture();
        assertThat(putConfig(fx.accountId(), PUT_BODY, fx.admin().bearer()).getStatus()).isEqualTo(200);
        MockHttpServletResponse r = getAs(base(fx.accountId()) + "/exports/incomes?year=2027&month=1&periodType=FINANCIAL_CYCLE", fx.admin().bearer());
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getHeader("Content-Disposition")).contains("ciclo_20261215-20270114");
        MockHttpServletResponse cal = getAs(base(fx.accountId()) + "/exports/incomes?year=2027&month=1", fx.admin().bearer());
        assertThat(cal.getHeader("Content-Disposition")).doesNotContain("ciclo_");
        assertThat(getAs(base(fx.accountId()) + "/exports/incomes?year=2027&month=1&periodType=FINANCIAL_CYCLE", fx.outsider().bearer()).getStatus()).isEqualTo(404);
        assertThat(getAs(base(fx.accountId()) + "/exports/incomes?year=2027&month=1&periodType=FINANCIAL_CYCLE", null).getStatus()).isEqualTo(401);
    }
}
