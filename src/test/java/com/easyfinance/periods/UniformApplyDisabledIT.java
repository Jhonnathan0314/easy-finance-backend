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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * CICLOS-01 R1: with the production default (apply disabled) a DIRECT call to the endpoint cannot apply the uniform cycle, whatever the caller sends.
 * Nothing is written, no lock-dependent work happens and the Idempotency-Key is not consumed. The preview stays available and says so.
 */
@TestPropertySource(properties = {"easyfinance.periods.legacy-entrypoints=false", "easyfinance.periods.uniform-apply-enabled=false"})
class UniformApplyDisabledIT extends PeriodsJwtITSupport {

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

    private String state(long accountId) {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM account_period_configs WHERE account_id = " + accountId + ")"
                + "||'/'||(SELECT COALESCE(md5(string_agg(t::text, '|' ORDER BY id)), '') FROM budgets t WHERE account_id = " + accountId + ")"
                + "||'/'||(SELECT COUNT(*) FROM audit_events WHERE account_id = " + accountId + " AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED')"
                + "||'/'||(SELECT COUNT(*) FROM receivable_idempotency_keys WHERE account_id = " + accountId + " AND operation = 'APPLY_PERIOD_CONFIG')", String.class);
    }

    @Test
    void aDirectCallWithAValidPreviewHashCannotApplyAndWritesNothing() throws Exception {
        Fx fx = accountWithBudgets();
        long a = fx.accountId();
        Reply preview = doGet(fx.admin(), url(a) + "/preview?day=15");
        assertThat(preview.status()).as("the preview is read-only and stays available").isEqualTo(200);
        assertThat(preview.body().path("applyEnabled").asBoolean(true)).isFalse();
        String hash = preview.body().path("previewHash").asText();
        assertThat(hash).isNotBlank();
        String before = state(a);

        Reply direct = doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "r1-direct-1");
        assertThat(direct.status()).isEqualTo(409);
        assertThat(direct.code()).isEqualTo("PERIOD_UNIFORM_APPLY_DISABLED");
        assertThat(state(a)).as("no configuration, budget, audit event or idempotency claim was written").isEqualTo(before);

        // retrying with the same key, a different key, a wrong hash or no hash at all: the same closed door, nothing consumed
        for (String body : new String[]{"{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "{\"cycleStartDay\":15,\"previewHash\":\"deadbeef\"}", "{\"cycleStartDay\":15}", "{\"cycleStartDay\":1,\"previewHash\":\"" + hash + "\"}"}) {
            assertThat(doPut(fx.admin(), url(a), body, "r1-direct-1").code()).isEqualTo("PERIOD_UNIFORM_APPLY_DISABLED");
            assertThat(doPut(fx.admin(), url(a), body, "r1-direct-other").code()).isEqualTo("PERIOD_UNIFORM_APPLY_DISABLED");
        }
        assertThat(state(a)).isEqualTo(before);
        assertThat(doGet(fx.member(), url(a)).status()).as("reads keep working").isEqualTo(200);
    }

    @Test
    void authorizationStillComesFirstAndTheOldEntryPointsStayClosed() throws Exception {
        Fx fx = accountWithBudgets();
        long a = fx.accountId();
        String hash = doGet(fx.admin(), url(a) + "/preview?day=15").body().path("previewHash").asText();
        assertThat(doPut(fx.member(), url(a), "{\"cycleStartDay\":15,\"previewHash\":\"" + hash + "\"}", "r1-member").status()).isEqualTo(403);
        assertThat(doPut(fx.admin(), url(a), "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}", null).code()).isEqualTo("PERIOD_MODEL_UNIFORM");
    }
}
