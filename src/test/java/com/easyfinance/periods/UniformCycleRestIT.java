package com.easyfinance.periods;

import com.easyfinance.shared.infrastructure.observability.IdempotencyKeyFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** CICLOS-01 F2 over HTTP with real JWTs: contracts, authorization, the closed entry points of the old model (409 PERIOD_MODEL_UNIFORM) and the Idempotency-Key. */
@TestPropertySource(properties = "easyfinance.periods.legacy-entrypoints=false") // the production default; the older suites run with the legacy entry points open (application-test.yml)
class UniformCycleRestIT extends PeriodsJwtITSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired IdempotencyKeyFilter idempotencyFilter;
    MockMvc http;

    @BeforeEach
    void http() {
        http = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).addFilters(idempotencyFilter).build();
    }

    private record Reply(int status, JsonNode body) {
        String code() {
            return body.path("code").asText("");
        }
    }

    private Reply call(MockHttpServletResponse r) throws Exception {
        String text = r.getContentAsString();
        return new Reply(r.getStatus(), text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text));
    }

    private Reply doGet(Actor who, String url) throws Exception {
        return call(http.perform(get(url).header("Authorization", who.bearer())).andReturn().getResponse());
    }

    private Reply doPut(Actor who, String url, String body, String key) throws Exception {
        var request = put(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return call(http.perform(request).andReturn().getResponse());
    }

    private Fx accountWithBudgets() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        for (YearMonth ym = YearMonth.of(2026, 9); !ym.isAfter(YearMonth.of(2027, 4)); ym = ym.plusMonths(1)) {
            jdbc.update("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?,?,?,?,'ACTIVE','CALENDAR_MONTH',?,?)",
                    fx.accountId(), ym.getYear(), ym.getMonthValue(), "B " + ym, java.sql.Date.valueOf(ym.atDay(1)), java.sql.Date.valueOf(ym.atEndOfMonth()));
        }
        return fx;
    }

    private static String url(long accountId) {
        return "/api/v1/accounts/" + accountId + "/period-config";
    }

    @Test
    void theOldEntryPointsAreClosedWithAClearConflict() throws Exception {
        Fx fx = accountWithBudgets();
        long a = fx.accountId();
        Reply forward = doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}", null);
        assertThat(forward.status()).isEqualTo(409);
        assertThat(forward.code()).isEqualTo("PERIOD_MODEL_UNIFORM");
        assertThat(doGet(fx.admin(), "/api/v1/accounts/" + a + "/budgets/period-adaptation/preview").code()).isEqualTo("PERIOD_MODEL_UNIFORM");
        assertThat(call(http.perform(post("/api/v1/accounts/" + a + "/budgets/period-adaptation/apply").header("Authorization", fx.admin().bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planHash\":\"x\"}")).andReturn().getResponse()).code()).isEqualTo("PERIOD_MODEL_UNIFORM");
        assertThat(doGet(fx.admin(), "/api/v1/accounts/" + a + "/budgets/cycle-adaptation-proposal?cycleStartDay=15&effectiveYear=2027&effectiveMonth=1").code()).isEqualTo("PERIOD_MODEL_UNIFORM");
        // nothing was written
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, a)).isZero();
        // reads of the account configuration keep working
        assertThat(doGet(fx.member(), url(a)).status()).isEqualTo(200);
    }

    @Test
    void previewAndApplyHonourAuthorizationHashAndIdempotencyKey() throws Exception {
        Fx fx = accountWithBudgets();
        long a = fx.accountId();
        assertThat(doGet(fx.member(), url(a) + "/preview?day=15").status()).isEqualTo(403);
        assertThat(doGet(fx.outsider(), url(a) + "/preview?day=15").status()).isEqualTo(404);
        assertThat(doGet(fx.admin(), url(a) + "/preview?day=29").status()).isEqualTo(422);
        assertThat(doGet(fx.admin(), url(a) + "/preview").status()).isEqualTo(400);

        Reply preview = doGet(fx.admin(), url(a) + "/preview?day=15");
        assertThat(preview.status()).isEqualTo(200);
        String hash = preview.body().get("previewHash").asText();
        assertThat(preview.body().get("budgetChanges")).hasSize(8);
        assertThat(preview.body().get("targetDay").asInt()).isEqualTo(15);

        assertThat(doPut(fx.member(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "key-member-0001").status()).isEqualTo(403);
        assertThat(doPut(fx.admin(), url(a), "{\"cycleStartDay\":15}", "key-nohash-0001").code()).isEqualTo("PERIOD_PREVIEW_HASH_REQUIRED");
        assertThat(doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", null).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"deadbeef\"}", "key-stale-0001").code()).isEqualTo("PERIOD_PREVIEW_STALE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ?", Integer.class, a)).isZero();

        Reply applied = doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "key-apply-0001");
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("currentPeriod").get("periodType").asText()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(jdbc.queryForObject("SELECT period_start FROM budgets WHERE account_id = ? AND year = 2027 AND month = 1", java.sql.Date.class, a).toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 15));
        // replay with the same key and body: same answer, nothing else written
        int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, a);
        Reply replay = doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "key-apply-0001");
        assertThat(replay.status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, a)).isEqualTo(audits);
        // the old read endpoints reflect the uniform cycle for every label, including the past (no transition cycle)
        Reply resolved = doGet(fx.member(), "/api/v1/accounts/" + a + "/periods/resolve?year=2026&month=10&periodType=FINANCIAL_CYCLE");
        assertThat(resolved.body().get("start").asText()).isEqualTo("2026-09-15");
        assertThat(resolved.body().get("end").asText()).isEqualTo("2026-10-14");
        assertThat(resolved.body().get("transition").asBoolean()).isFalse();
    }

    @Test
    void whenTheApplyIsEnabledByConfigurationThePreviewSaysSo() throws Exception {
        Fx fx = accountWithBudgets();
        // this suite runs with uniform-apply-enabled=true (test profile); UniformApplyDisabledIT covers the production default
        assertThat(doGet(fx.admin(), url(fx.accountId()) + "/preview?day=15").body().path("applyEnabled").asBoolean(false)).isTrue();
    }
}
