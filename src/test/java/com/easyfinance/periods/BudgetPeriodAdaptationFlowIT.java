package com.easyfinance.periods;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** COR-04B end to end on PostgreSQL with real JWT: the scenario of account 1 (business date 2026-12-11, 56 calendar budgets, validity day 15 / 2027-01 pending). */
class BudgetPeriodAdaptationFlowIT extends BudgetAdaptationITSupport {

    private static final YearMonth FIRST = YearMonth.of(2024, 1);
    private static final YearMonth LAST = YearMonth.of(2028, 8);

    @Test
    void accountOneScenarioPreviewApplyAndReplay() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(FIRST, LAST, holder);
        Seed seed = holder[0];
        assertThat(seed.budgetIds()).hasSize(56);
        // another account with its own calendar budgets must stay untouched
        Seed otherSeed = seed(fx.otherAccountId(), fx.outsider().participantId(), YearMonth.of(2026, 11), YearMonth.of(2027, 3));

        Map<String, String> dataBefore = fingerprint(fx.accountId());
        Map<String, String> otherBefore = fingerprint(fx.otherAccountId());
        Map<Long, String> periodsBefore = periods(fx.accountId());
        Map<Long, String> otherPeriodsBefore = periods(fx.otherAccountId());
        Map<String, Object> previous35 = jdbc.queryForMap("SELECT COUNT(*) AS n, md5(string_agg(t::text, '|' ORDER BY t.id)) AS h FROM budgets t WHERE t.account_id = ? AND (t.year < 2026 OR (t.year = 2026 AND t.month < 12))", fx.accountId());
        assertThat(previous35.get("n")).isEqualTo(35L);

        // ---- preview (read only)
        Reply preview = preview(fx.admin(), fx.accountId());
        assertThat(preview.status()).as(preview.body().toString()).isEqualTo(200);
        JsonNode plan = preview.body();
        assertThat(plan.get("accountId").asLong()).isEqualTo(fx.accountId());
        assertThat(plan.get("businessDate").asText()).isEqualTo("2026-12-11");
        assertThat(plan.get("configs")).hasSize(1);
        assertThat(plan.get("configs").get(0).get("cycleStartDay").asInt()).isEqualTo(15);
        assertThat(plan.get("summary").get("adapt").asInt()).isEqualTo(21);
        assertThat(plan.get("summary").get("noChange").asInt()).isEqualTo(35);
        assertThat(plan.get("summary").get("blocked").asInt()).isZero();
        assertThat(plan.get("items")).hasSize(56);
        String hash = plan.get("planHash").asText();
        assertThat(hash).matches("[0-9a-f]{64}");

        JsonNode dec = item(plan, 2026, 12);
        assertThat(dec.get("action").asText()).isEqualTo("ADAPT");
        assertThat(dec.get("currentPeriodType").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(dec.get("currentStart").asText()).isEqualTo("2026-12-01");
        assertThat(dec.get("currentEnd").asText()).isEqualTo("2026-12-31");
        assertThat(dec.get("targetPeriodType").asText()).isEqualTo("FINANCIAL_CYCLE");
        assertThat(dec.get("targetStart").asText()).isEqualTo("2026-12-01");
        assertThat(dec.get("targetEnd").asText()).isEqualTo("2026-12-14");
        assertThat(dec.get("transition").asBoolean()).isTrue();
        assertThat(dec.get("blockers")).isEmpty();
        assertThat(dec.get("activeSubBudgets").asInt()).isEqualTo(36);
        assertThat(dec.get("impactsByStatus").get("PAID").asInt()).isEqualTo(4);
        assertThat(dec.get("impactsByStatus").get("ACTIVE").asInt()).isZero();
        assertThat(dec.get("plannedTotal").decimalValue()).isEqualByComparingTo("5696000"); // 32 manual (3.2M + 496k) + 4 x 500k
        assertThat(dec.get("expensesCurrentRange").get("count").asInt()).isEqualTo(5); // 12-02, 12-10, 12-12, 12-20, 12-31
        assertThat(dec.get("expensesTargetRange").get("count").asInt()).isEqualTo(3);  // 12-02, 12-10, 12-12
        assertThat(item(plan, 2027, 1).get("targetStart").asText()).isEqualTo("2026-12-15");
        assertThat(item(plan, 2027, 1).get("transition").asBoolean()).isFalse();
        assertThat(item(plan, 2026, 11).get("action").asText()).isEqualTo("NO_CHANGE");
        assertThat(item(plan, 2027, 6).get("activeSubBudgets").asInt()).isZero();
        assertThat(item(plan, 2027, 6).get("impactsByStatus").get("CANCELLED").asInt()).isEqualTo(1);
        // the preview wrote nothing
        assertThat(periods(fx.accountId())).isEqualTo(periodsBefore);
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(preview(fx.admin(), fx.accountId()).body().get("planHash").asText()).as("stable hash").isEqualTo(hash);

        // ---- apply
        Reply applied = apply(fx.admin(), fx.accountId(), hash);
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("status").asText()).isEqualTo("APPLIED");
        assertThat(applied.body().get("planHash").asText()).isEqualTo(hash);
        assertThat(applied.body().get("appliedAt").asText()).isNotBlank();
        assertThat(applied.body().get("adapted")).hasSize(21);
        JsonNode first = applied.body().get("adapted").get(0);
        assertThat(first.get("year").asInt()).isEqualTo(2026);
        assertThat(first.get("month").asInt()).isEqualTo(12);
        assertThat(first.get("from").get("type").asText()).isEqualTo("CALENDAR_MONTH");
        assertThat(first.get("to").get("end").asText()).isEqualTo("2026-12-14");

        // exact final ranges
        assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("FINANCIAL_CYCLE 2026-12-01 2026-12-14");
        assertThat(rangeOf(fx.accountId(), 2027, 1)).isEqualTo("FINANCIAL_CYCLE 2026-12-15 2027-01-14");
        assertThat(rangeOf(fx.accountId(), 2027, 2)).isEqualTo("FINANCIAL_CYCLE 2027-01-15 2027-02-14");
        assertThat(rangeOf(fx.accountId(), 2027, 3)).isEqualTo("FINANCIAL_CYCLE 2027-02-15 2027-03-14");
        assertThat(rangeOf(fx.accountId(), 2028, 2)).isEqualTo("FINANCIAL_CYCLE 2028-01-15 2028-02-14");
        assertThat(rangeOf(fx.accountId(), 2028, 8)).isEqualTo("FINANCIAL_CYCLE 2028-07-15 2028-08-14");
        // contiguity of the whole chain: no gaps, no overlaps
        List<String> chain = jdbc.queryForList("SELECT period_start::text || '/' || period_end::text FROM budgets WHERE account_id = ? AND (year > 2026 OR (year = 2026 AND month >= 11)) ORDER BY year, month", String.class, fx.accountId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT period_start, LAG(period_end) OVER (ORDER BY year, month) AS prev_end FROM budgets WHERE account_id = ?) x WHERE prev_end IS NOT NULL AND period_start <> prev_end + 1", Integer.class, fx.accountId()))
                .as("gaps/overlaps in %s", chain).isZero();
        assertThat(overlaps(fx.accountId())).isZero();

        // untouched: identity, sub-budgets, impacts, expenses, incomes, debts, payments (hash), the 35 previous budgets, the other account
        assertThat(fingerprint(fx.accountId())).isEqualTo(dataBefore);
        assertThat(jdbc.queryForMap("SELECT COUNT(*) AS n, md5(string_agg(t::text, '|' ORDER BY t.id)) AS h FROM budgets t WHERE t.account_id = ? AND (t.year < 2026 OR (t.year = 2026 AND t.month < 12))", fx.accountId())).isEqualTo(previous35);
        assertThat(fingerprint(fx.otherAccountId())).isEqualTo(otherBefore);
        assertThat(periods(fx.otherAccountId())).isEqualTo(otherPeriodsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND status <> 'ACTIVE'", Integer.class, fx.accountId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND updated_by IS NOT NULL", Integer.class, fx.accountId())).isEqualTo(21);

        // budget execution is now computed over the new ranges
        Reply decExec = getJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/analytics/budget-vs-expenses-by-category?year=2026&month=12");
        assertThat(decExec.status()).isEqualTo(200);
        assertThat(decExec.body().get("from").asText()).isEqualTo("2026-12-01");
        assertThat(decExec.body().get("to").asText()).isEqualTo("2026-12-14");
        assertThat(decExec.body().get("items").get(0).get("spentAmount").decimalValue()).isEqualByComparingTo("30000"); // 12-02, 12-10, 12-12 (12-20 and 12-31 moved out of December)
        Reply janExec = getJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/analytics/budget-vs-expenses-by-category?year=2027&month=1");
        assertThat(janExec.body().get("from").asText()).isEqualTo("2026-12-15");
        assertThat(janExec.body().get("to").asText()).isEqualTo("2027-01-14");
        Reply decSummary = getJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/analytics/budget-summary?year=2026&month=12");
        assertThat(decSummary.body().get("periodStart").asText()).isEqualTo("2026-12-01");
        assertThat(decSummary.body().get("periodEnd").asText()).isEqualTo("2026-12-14");
        assertThat(decSummary.body().get("budgetId").asLong()).isEqualTo(seed.id(2026, 12));
        assertThat(decSummary.body().get("paidImpactsCount").asInt()).isEqualTo(4);
        Reply janSummary = getJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/analytics/budget-summary?year=2027&month=1");
        assertThat(janSummary.body().get("periodStart").asText()).isEqualTo("2026-12-15");
        assertThat(janSummary.body().get("periodEnd").asText()).isEqualTo("2027-01-14");

        // audit and registry
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isEqualTo(21);
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTATION_APPLIED")).isEqualTo(1);
        assertThat(appliedRows(fx.accountId())).isEqualTo(1);
        Map<String, Object> decEvent = jdbc.queryForMap("SELECT previous_state_json::text AS prev, new_state_json::text AS cur, metadata_json::text AS meta FROM audit_events WHERE account_id = ? AND event_type = 'BUDGET_PERIOD_ADAPTED' AND aggregate_id = ?",
                fx.accountId(), seed.id(2026, 12));
        assertThat(decEvent.get("prev").toString()).contains("CALENDAR_MONTH").contains("2026-12-01").contains("2026-12-31");
        assertThat(decEvent.get("cur").toString()).contains("FINANCIAL_CYCLE").contains("2026-12-14");
        assertThat(decEvent.get("meta").toString()).contains(hash);
        assertThat(jdbc.queryForObject("SELECT metadata_json::text FROM audit_events WHERE account_id = ? AND event_type = 'BUDGET_PERIOD_ADAPTATION_APPLIED'", String.class, fx.accountId())).contains(hash).contains("\"adaptedCount\": 21");

        // ---- replay: same hash again = nothing is written, nothing is audited
        Map<Long, String> periodsAfter = periods(fx.accountId());
        Reply replay = apply(fx.admin(), fx.accountId(), hash);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("status").asText()).isEqualTo("ALREADY_APPLIED");
        assertThat(replay.body().get("planHash").asText()).isEqualTo(hash);
        assertThat(replay.body().get("adapted")).hasSize(21);
        assertThat(replay.body().get("appliedAt").asText()).isNotBlank();
        assertThat(periods(fx.accountId())).isEqualTo(periodsAfter);
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isEqualTo(21);
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTATION_APPLIED")).isEqualTo(1);
        assertThat(appliedRows(fx.accountId())).isEqualTo(1);

        // the new preview has nothing left to adapt; its (empty) hash is not an applied plan and writes nothing either
        Reply after = preview(fx.admin(), fx.accountId());
        assertThat(after.body().get("summary").get("adapt").asInt()).isZero();
        assertThat(after.body().get("summary").get("noChange").asInt()).isEqualTo(56);
        Reply nothing = apply(fx.admin(), fx.accountId(), after.body().get("planHash").asText());
        assertThat(nothing.status()).isEqualTo(200);
        assertThat(nothing.body().get("status").asText()).isEqualTo("NOTHING_TO_ADAPT");
        assertThat(appliedRows(fx.accountId())).isEqualTo(1);
        assertThat(otherSeed.budgetIds()).hasSize(5);
    }

    @Test
    void staleHashIsRejectedAndAnyRelevantChangeInvalidatesIt() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<Long, String> before = periods(fx.accountId());

        // another PUT of an affected budget (rename) changes its version
        Reply rename = putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/budgets/2027/2", "{\"name\":\"renamed\",\"status\":\"ACTIVE\"}");
        assertThat(rename.status()).isEqualTo(200);
        Reply stale = apply(fx.admin(), fx.accountId(), hash);
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.code()).isEqualTo("BUDGET_ADAPTATION_PLAN_STALE");
        assertThat(periods(fx.accountId())).isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();

        // a different validity (replaces the pending one) invalidates the new hash too
        String hash2 = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        assertThat(hash2).isNotEqualTo(hash);
        assertThat(putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/period-config", "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":1}").status()).isEqualTo(200);
        assertThat(apply(fx.admin(), fx.accountId(), hash2).code()).isEqualTo("BUDGET_ADAPTATION_PLAN_STALE");
        assertThat(periods(fx.accountId())).isEqualTo(before);

        // garbage hashes
        assertThat(apply(fx.admin(), fx.accountId(), "0".repeat(64)).status()).isEqualTo(409);
        assertThat(putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/budgets/period-adaptation/apply", "{}").status()).as("PUT is not allowed").isNotEqualTo(200);
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base(fx.accountId()) + "/apply").header("Authorization", fx.admin().bearer())
                .contentType("application/json").content("{}")).andReturn().getResponse().getStatus()).isEqualTo(400);

        // with the fresh plan (day 20) the apply works and is consistent with the new validity
        String hash3 = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        assertThat(apply(fx.admin(), fx.accountId(), hash3).body().get("status").asText()).isEqualTo("APPLIED");
        assertThat(rangeOf(fx.accountId(), 2027, 1)).isEqualTo("FINANCIAL_CYCLE 2026-12-20 2027-01-19");
        assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("FINANCIAL_CYCLE 2026-12-01 2026-12-19");
        assertThat(overlaps(fx.accountId())).isZero();
        // the renamed budget keeps its name (only the period columns were written)
        assertThat(jdbc.queryForObject("SELECT name FROM budgets WHERE account_id = ? AND year = 2027 AND month = 2", String.class, fx.accountId())).isEqualTo("renamed");
    }

    @Test
    void afterAnAdaptationAConfigurationThatWouldUndoItIsRejected() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String cfg = "/api/v1/accounts/" + fx.accountId() + "/period-config";
        // before any adaptation the pending validity can still be replaced and reverted (EF-07 behaviour unchanged)
        assertThat(putJson(fx.admin(), cfg, "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":1}").status()).isEqualTo(200);
        assertThat(putJson(fx.admin(), cfg, "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}").status()).isEqualTo(200);
        assertThat(apply(fx.admin(), fx.accountId(), preview(fx.admin(), fx.accountId()).body().get("planHash").asText()).status()).isEqualTo(200);
        Map<Long, String> adapted = periods(fx.accountId());
        int audits = auditCount(fx.accountId(), "ACCOUNT_PERIOD_CONFIG_REPLACED") + auditCount(fx.accountId(), "ACCOUNT_PERIOD_CONFIG_SET");

        for (String body : List.of("{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":1}",   // replace the adapted pending validity
                "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":2}",                       // move it one label later
                "{\"cycleStartDay\":1,\"effectiveYear\":2027,\"effectiveMonth\":1}",                        // revert to calendar months
                "{\"cycleStartDay\":10,\"effectiveYear\":2027,\"effectiveMonth\":3}")) {                    // a different validity that also replaces the pending one
            Reply r = putJson(fx.admin(), cfg, body);
            assertThat(r.status()).as(body).isEqualTo(422);
            assertThat(r.code()).isEqualTo("PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS");
            assertThat(r.body().get("message").asText()).isNotBlank();
        }
        assertThat(jdbc.queryForObject("SELECT cycle_start_day || '/' || effective_year || '/' || effective_month FROM account_period_configs WHERE account_id = ?", String.class, fx.accountId())).isEqualTo("15/2027/1");
        assertThat(periods(fx.accountId())).isEqualTo(adapted);
        assertThat(auditCount(fx.accountId(), "ACCOUNT_PERIOD_CONFIG_REPLACED") + auditCount(fx.accountId(), "ACCOUNT_PERIOD_CONFIG_SET")).isEqualTo(audits);
        // the identical PUT is still idempotent
        assertThat(putJson(fx.admin(), cfg, "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}").status()).isEqualTo(200);

        // once the validity has started, a LATER validity that leaves every adapted label unchanged is allowed; one reaching an adapted label is not
        today("2026-12-20");
        assertThat(putJson(fx.admin(), cfg, "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":3}").status()).as("2027-03 was adapted with day 15").isEqualTo(422);
        Reply later = putJson(fx.admin(), cfg, "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":6}");
        assertThat(later.status()).as(later.body().toString()).isEqualTo(200);
        assertThat(periods(fx.accountId())).isEqualTo(adapted);
        // an account of another administrator is unaffected by these adaptations
        assertThat(putJson(fx.outsider(), "/api/v1/accounts/" + fx.otherAccountId() + "/period-config", "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":3}").status()).isEqualTo(200);
    }

    @Test
    void aBudgetPutAfterTheAdaptationKeepsTheAdaptedRange() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        assertThat(apply(fx.admin(), fx.accountId(), preview(fx.admin(), fx.accountId()).body().get("planHash").asText()).status()).isEqualTo(200);
        Map<Long, String> adapted = periods(fx.accountId());
        for (int month = 1; month <= 3; month++) {
            assertThat(putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/budgets/2027/" + month, "{\"name\":\"after " + month + "\",\"status\":\"CLOSED\"}").status()).isEqualTo(200);
        }
        assertThat(periods(fx.accountId())).as("PUT only writes name/status").isEqualTo(adapted);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND name LIKE 'after%' AND status = 'CLOSED'", Integer.class, fx.accountId())).isEqualTo(3);
    }

    @Test
    void atomicityALateFailureRollsEverythingBack() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map<String, String> dataBefore = fingerprint(fx.accountId());
        Map<Long, String> periodsBefore = periods(fx.accountId());
        String rowsBefore = jdbc.queryForList("SELECT t::text FROM budgets t WHERE account_id = ? ORDER BY id", String.class, fx.accountId()).toString();

        // (1) the audit of the LAST item fails: every earlier UPDATE and audit event must disappear
        jdbc.execute("CREATE OR REPLACE FUNCTION cor04b_fail_audit() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'forced audit failure'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER trg_cor04b_fail_audit BEFORE INSERT ON audit_events FOR EACH ROW WHEN (NEW.event_type = 'BUDGET_PERIOD_ADAPTATION_APPLIED' AND NEW.account_id = " + fx.accountId() + ") EXECUTE FUNCTION cor04b_fail_audit()");
        try {
            Reply failed = apply(fx.admin(), fx.accountId(), hash);
            assertThat(failed.status()).isEqualTo(500);
        } finally {
            jdbc.execute("DROP TRIGGER trg_cor04b_fail_audit ON audit_events");
        }
        assertNothingChanged(fx, dataBefore, periodsBefore, rowsBefore);

        // (2) a late budget UPDATE fails (2027-03 is the last one to move)
        jdbc.execute("CREATE OR REPLACE FUNCTION cor04b_fail_update() RETURNS trigger AS $$ BEGIN IF NEW.account_id = " + fx.accountId() + " AND NEW.period_start = DATE '2027-02-15' THEN RAISE EXCEPTION 'forced update failure'; END IF; RETURN NEW; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER trg_cor04b_fail_update BEFORE UPDATE ON budgets FOR EACH ROW EXECUTE FUNCTION cor04b_fail_update()");
        try {
            assertThat(apply(fx.admin(), fx.accountId(), hash).status()).isEqualTo(500);
        } finally {
            jdbc.execute("DROP TRIGGER trg_cor04b_fail_update ON budgets");
        }
        assertNothingChanged(fx, dataBefore, periodsBefore, rowsBefore);

        // without the faults the same plan applies (the failed attempts left no residue: the hash is still current)
        Reply ok = apply(fx.admin(), fx.accountId(), hash);
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        assertThat(ok.body().get("status").asText()).isEqualTo("APPLIED");
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isEqualTo(4);
    }

    private void assertNothingChanged(Fx fx, Map<String, String> dataBefore, Map<Long, String> periodsBefore, String rowsBefore) {
        assertThat(periods(fx.accountId())).isEqualTo(periodsBefore);
        assertThat(jdbc.queryForList("SELECT t::text FROM budgets t WHERE account_id = ? ORDER BY id", String.class, fx.accountId()).toString()).as("whole budget rows incl. updated_at").isEqualTo(rowsBefore);
        assertThat(fingerprint(fx.accountId())).isEqualTo(dataBefore);
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isZero();
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTATION_APPLIED")).isZero();
    }

    // ------------------------------------------------------------------------------------------------ blockers

    @Test
    void closedPeriodBlocksWithTheLaterBusinessDate() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        today("2027-01-20"); // the validity has started: December and January are closed for the adaptation
        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        assertThat(item(plan, 2026, 12).get("action").asText()).isEqualTo("BLOCKED");
        assertThat(item(plan, 2026, 12).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_PERIOD_CLOSED");
        assertThat(item(plan, 2027, 1).get("action").asText()).isEqualTo("BLOCKED");
        assertThat(item(plan, 2027, 1).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_PERIOD_CLOSED");
        assertThat(item(plan, 2026, 11).get("action").asText()).as("history: NO_CHANGE, not blocked").isEqualTo("NO_CHANGE");
        // the blocked budgets keep their ranges, so the next ones would overlap them: the block cascades (all or nothing anyway)
        assertThat(item(plan, 2027, 2).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_PERIOD_OVERLAP");
        assertThat(plan.get("summary").get("blocked").asInt()).isEqualTo(4);

        Map<Long, String> before = periods(fx.accountId());
        Reply blocked = apply(fx.admin(), fx.accountId(), plan.get("planHash").asText());
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.code()).isEqualTo("BUDGET_ADAPTATION_BLOCKED");
        assertThat(blocked.body().get("details").toString()).contains("BUDGET_PERIOD_CLOSED").contains("2026-12");
        assertThat(periods(fx.accountId())).isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isZero();
    }

    @Test
    void activeImpactBlocksAndNothingIsWritten() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        Seed seed = holder[0];
        long debt = debt(fx.accountId(), fx.admin().participantId(), "pending installment");
        long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type, debt_id) VALUES (?,?,?,?,?,'ACTIVE','DEBT_DERIVED',?) RETURNING id",
                Long.class, fx.accountId(), seed.id(2027, 2), seed.category(), "pending", 100_000, debt);
        jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, paid_amount, status) VALUES (?,?,?,?,2027,2,100000,0,'ACTIVE')",
                fx.accountId(), seed.id(2027, 2), sub, debt);

        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        assertThat(item(plan, 2027, 2).get("action").asText()).isEqualTo("BLOCKED");
        assertThat(item(plan, 2027, 2).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_IMPACT_PENDING");
        assertThat(item(plan, 2027, 2).get("impactsByStatus").get("ACTIVE").asInt()).isEqualTo(1);
        assertThat(item(plan, 2026, 12).get("action").asText()).as("the others are still ADAPT").isEqualTo("ADAPT");

        Map<Long, String> before = periods(fx.accountId());
        Reply blocked = apply(fx.admin(), fx.accountId(), plan.get("planHash").asText());
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.code()).isEqualTo("BUDGET_ADAPTATION_BLOCKED");
        assertThat(blocked.body().get("details").toString()).contains("BUDGET_IMPACT_PENDING");
        assertThat(periods(fx.accountId())).as("all or nothing: not even the unblocked budgets moved").isEqualTo(before);
        assertThat(appliedRows(fx.accountId())).isZero();
    }

    @Test
    void paidImpactWithAPaymentOutsideTheTargetRangeBlocks() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        Seed seed = holder[0];
        // the debt with the PAID december impact also has a payment dated 2026-12-20: inside the current range, outside the target (12-01..12-14)
        long late = payment(fx.accountId(), seed.debtPaidDec(), fx.admin().participantId(), "2026-12-20");
        // a payment of the same debt dated inside both ranges or in another budget's range does not matter
        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        JsonNode dec = item(plan, 2026, 12);
        assertThat(dec.get("action").asText()).isEqualTo("BLOCKED");
        assertThat(dec.get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_IMPACT_OUT_OF_RANGE");
        assertThat(dec.get("blockers").get(0).get("message").asText()).contains("payment " + late).contains("2026-12-20");

        Reply blocked = apply(fx.admin(), fx.accountId(), plan.get("planHash").asText());
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.body().get("details").toString()).contains("BUDGET_IMPACT_OUT_OF_RANGE");
        assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("CALENDAR_MONTH 2026-12-01 2026-12-31");

        // a CANCELLED payment is ignored: the same plan becomes ADAPT again
        jdbc.update("UPDATE debt_payments SET status = 'CANCELLED' WHERE id = ?", late);
        assertThat(item(preview(fx.admin(), fx.accountId()).body(), 2026, 12).get("action").asText()).isEqualTo("ADAPT");
    }

    @Test
    void overlapWithABudgetThatIsNotAdaptedBlocks() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        today("2027-01-05"); // December is closed (kept as 12-01..12-31) and January's target 12-15..01-14 is still open: it would overlap December
        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        assertThat(item(plan, 2026, 12).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_PERIOD_CLOSED");
        List<String> codes = new ArrayList<>();
        item(plan, 2027, 1).get("blockers").forEach(b -> codes.add(b.get("code").asText()));
        assertThat(codes).containsExactly("BUDGET_PERIOD_OVERLAP");
        Reply blocked = apply(fx.admin(), fx.accountId(), plan.get("planHash").asText());
        assertThat(blocked.status()).isEqualTo(422);
        assertThat(blocked.body().get("details").toString()).contains("BUDGET_PERIOD_OVERLAP");
        assertThat(overlaps(fx.accountId())).isZero();
    }

    @Test
    void statusIsKeptAndDoesNotPreventTheAdaptation() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        jdbc.update("UPDATE budgets SET status = 'CLOSED' WHERE id = ?", holder[0].id(2026, 12));
        jdbc.update("UPDATE budgets SET status = 'ARCHIVED' WHERE id = ?", holder[0].id(2027, 3));
        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        assertThat(item(plan, 2026, 12).get("action").asText()).isEqualTo("ADAPT");
        assertThat(item(plan, 2026, 12).get("status").asText()).isEqualTo("CLOSED");
        assertThat(apply(fx.admin(), fx.accountId(), plan.get("planHash").asText()).body().get("status").asText()).isEqualTo("APPLIED");
        assertThat(jdbc.queryForObject("SELECT status FROM budgets WHERE id = ?", String.class, holder[0].id(2026, 12))).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT status FROM budgets WHERE id = ?", String.class, holder[0].id(2027, 3))).isEqualTo("ARCHIVED");
    }

    @Test
    void anAccountWithoutPendingValidityHasNothingToAdapt() throws Exception {
        today("2026-12-11");
        Fx fx = fixture();
        seed(fx.accountId(), fx.admin().participantId(), YearMonth.of(2026, 11), YearMonth.of(2027, 3));
        JsonNode plan = preview(fx.admin(), fx.accountId()).body();
        assertThat(plan.get("configs")).isEmpty();
        assertThat(plan.get("summary").get("adapt").asInt()).isZero();
        assertThat(plan.get("summary").get("noChange").asInt()).isEqualTo(5);
        assertThat(apply(fx.admin(), fx.accountId(), plan.get("planHash").asText()).body().get("status").asText()).isEqualTo("NOTHING_TO_ADAPT");
    }
}
