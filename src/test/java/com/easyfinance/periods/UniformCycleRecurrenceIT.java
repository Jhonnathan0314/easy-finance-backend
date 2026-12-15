package com.easyfinance.periods;

import com.easyfinance.alerts.application.usecase.AlertUseCase;
import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.periods.application.response.PeriodResponses.UniformPreviewView;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.UniformCyclePlanner;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CICLOS-01 F2 / D-G: occurrences of CYCLE recurrences (CYCLE_START / CYCLE_END / DAY_n) are MATERIALISED with the windows in force when they were generated, and budget alerts are keyed by
 * the window of their budget. applyUniform removes only what is regenerable (future, unconfirmed, unlinked) and the normal refresh regenerates it with the new windows.
 */
class UniformCycleRecurrenceIT extends PeriodsITSupport {

    @Autowired UniformCyclePort uniform;
    @Autowired AlertUseCase alerts;

    @AfterEach
    void clear() {
        RequestIdempotencyContext.clear();
    }

    private void rule(long account, long participant, String description, String frequency, String daySpec, String key) {
        alerts.createRule(account, new AlertUseCase.CreateRule("EXPENSE", description, new BigDecimal("100"), participant, null, null, null, frequency, daySpec, LocalDate.of(2026, 12, 1), null, key));
    }

    private List<String> occurrenceDates(long account, String description) {
        return jdbc.queryForList("SELECT o.scheduled_on::text FROM recurrence_occurrences o JOIN recurrence_rules r ON r.id = o.rule_id WHERE o.account_id = ? AND r.description = ? ORDER BY o.scheduled_on", String.class, account, description);
    }

    @Test
    void cycleRecurrencesAreRegeneratedWithTheNewWindowsAndHistoryIsKept() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long a = fx.accountId();
        currentUser.as(fx.admin());
        for (YearMonth ym = YearMonth.of(2026, 10); !ym.isAfter(YearMonth.of(2027, 5)); ym = ym.plusMonths(1)) {
            jdbc.update("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?,?,?,?,'ACTIVE','CALENDAR_MONTH',?,?)",
                    a, ym.getYear(), ym.getMonthValue(), "B " + ym, java.sql.Date.valueOf(ym.atDay(1)), java.sql.Date.valueOf(ym.atEndOfMonth()));
        }
        rule(a, fx.admin(), "Cycle end", "CYCLE", "CYCLE_END", "key-rule-end-" + a);
        rule(a, fx.admin(), "Cycle start", "CYCLE", "CYCLE_START", "key-rule-start-" + a);
        rule(a, fx.admin(), "Cycle day 20", "CYCLE", "DAY_20", "key-rule-day-" + a);
        rule(a, fx.admin(), "Monthly day 15", "MONTHLY", "DAY_15", "key-rule-monthly-" + a);
        alerts.refresh(a);

        // under the calendar model the windows start on calendar boundaries. (EF-18's refresh does not read day_spec today, so every CYCLE rule lands on the window start: pre-existing,
        // reported separately; this test only relies on "dates are computed from the windows in force".)
        assertThat(occurrenceDates(a, "Cycle start")).contains("2027-01-01", "2027-02-01");
        List<String> monthlyBefore = occurrenceDates(a, "Monthly day 15");
        assertThat(monthlyBefore).isNotEmpty();

        // history that must survive: a confirmed and a skipped future occurrence, and the alert rows around them
        jdbc.update("UPDATE recurrence_occurrences SET state = 'CONFIRMED_EXTERNALLY' WHERE account_id = ? AND scheduled_on = DATE '2027-01-01' AND rule_id = (SELECT id FROM recurrence_rules WHERE account_id = ? AND description = 'Cycle end')", a, a);
        jdbc.update("UPDATE recurrence_occurrences SET state = 'SKIPPED' WHERE account_id = ? AND scheduled_on = DATE '2027-02-01' AND rule_id = (SELECT id FROM recurrence_rules WHERE account_id = ? AND description = 'Cycle end')", a, a);
        // budget alerts: one keyed by the CURRENT window of a budget that is about to change, one keyed by a window no budget has, and an unrelated alert
        long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?, (SELECT id FROM budgets WHERE account_id = ? AND year = 2026 AND month = 12), ?, 'Plan', 1000, 'ACTIVE', 'MANUAL') RETURNING id",
                Long.class, a, a, category(a, "EXPENSE"));
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-12-01:2026-12-31");
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-11-05:2026-12-04");
        insertAlert(a, "FORECAST_DEFICIT", "FORECAST:BASE:3:2027-01");
        int plannedFutureCycle = jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_occurrences o JOIN recurrence_rules r ON r.id = o.rule_id WHERE o.account_id = ? AND r.frequency = 'CYCLE' AND o.state = 'PLANNED' AND o.scheduled_on >= DATE '2026-12-10'", Integer.class, a);
        assertThat(plannedFutureCycle).isPositive();

        UniformPreviewView preview = uniform.preview(a, 15);
        assertThat(preview.cycleOccurrencesToRegenerate()).isEqualTo(plannedFutureCycle);
        assertThat(preview.staleBudgetAlertsToRemove()).isEqualTo(2);
        RequestIdempotencyContext.set("key-apply-rec-" + a);
        uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()));
        RequestIdempotencyContext.clear();

        // regenerable data removed, history and non-cycle data intact
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_occurrences o JOIN recurrence_rules r ON r.id = o.rule_id WHERE o.account_id = ? AND r.frequency = 'CYCLE' AND o.state IN ('PLANNED','DUE') AND o.scheduled_on >= DATE '2026-12-10'", Integer.class, a)).isZero();
        assertThat(occurrenceDates(a, "Cycle end")).containsExactlyInAnyOrder("2026-12-01", "2027-01-01", "2027-02-01"); // the past one, the confirmed and the skipped one
        assertThat(occurrenceDates(a, "Monthly day 15")).isEqualTo(monthlyBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id = ? AND dedup_key LIKE 'BUDGET:%'", Integer.class, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id = ? AND dedup_key = 'FORECAST:BASE:3:2027-01'", Integer.class, a)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT metadata_json->>'cycleOccurrencesRemoved' FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", String.class, a)).isEqualTo(String.valueOf(plannedFutureCycle));

        // the normal refresh regenerates them with the NEW windows
        alerts.refresh(a);
        PeriodResolver r = UniformCyclePlanner.uniformResolver(15);
        Set<String> windowStarts = new HashSet<>();
        for (YearMonth ym = YearMonth.of(2026, 10); !ym.isAfter(YearMonth.of(2027, 6)); ym = ym.plusMonths(1)) {
            windowStarts.add(r.start(ym).toString());
        }
        List<String> starts = occurrenceDates(a, "Cycle start").stream().filter(d -> d.compareTo("2026-12-10") >= 0).toList(); // the earlier one is history
        assertThat(starts).contains("2026-12-15", "2027-01-15", "2027-02-15");
        assertThat(starts).as("every regenerated date is a start of a window of the NEW cycle").allMatch(windowStarts::contains);
        assertThat(starts).as("nothing left from the calendar windows").doesNotContain("2027-01-01", "2027-02-01", "2027-03-01");
        assertThat(starts.stream().distinct().count()).as("one occurrence per window").isEqualTo(starts.size());
        // the preserved history is still there next to the regenerated dates
        assertThat(occurrenceDates(a, "Cycle end")).contains("2027-01-01", "2027-02-01");
    }

    private void budgets(long a, int fromYear, int fromMonth, int toYear, int toMonth) {
        for (YearMonth ym = YearMonth.of(fromYear, fromMonth); !ym.isAfter(YearMonth.of(toYear, toMonth)); ym = ym.plusMonths(1)) {
            jdbc.update("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?,?,?,?,'ACTIVE','CALENDAR_MONTH',?,?)",
                    a, ym.getYear(), ym.getMonthValue(), "B " + ym, java.sql.Date.valueOf(ym.atDay(1)), java.sql.Date.valueOf(ym.atEndOfMonth()));
        }
    }

    private long alertOf(long account, String dedupKey) {
        return jdbc.queryForObject("SELECT id FROM financial_alerts WHERE account_id = ? AND dedup_key = ?", Long.class, account, dedupKey);
    }

    private void recipientState(long alertId, String state) {
        jdbc.update("UPDATE financial_alert_recipients SET state = ? WHERE alert_id = ?", state, alertId);
    }

    @Test
    void handledAlertsAndTheirHistoryArePreserved() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long a = fx.accountId();
        currentUser.as(fx.admin());
        budgets(a, 2026, 10, 2027, 5);
        rule(a, fx.admin(), "Cycle start", "CYCLE", "CYCLE_START", "key-rule-h-" + a);
        alerts.refresh(a);
        long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?, (SELECT id FROM budgets WHERE account_id = ? AND year = 2026 AND month = 12), ?, 'Plan', 1000, 'ACTIVE', 'MANUAL') RETURNING id",
                Long.class, a, a, category(a, "EXPENSE"));
        // budget alerts keyed by a window that changes: unread (regenerable), dismissed, resolved, snoozed (handled)
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-12-01:2026-12-31");
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-11-05:2026-12-04");
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-10-05:2026-11-04");
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-09-05:2026-10-04");
        recipientState(alertOf(a, "BUDGET:" + sub + ":2026-11-05:2026-12-04"), "DISMISSED");
        recipientState(alertOf(a, "BUDGET:" + sub + ":2026-10-05:2026-11-04"), "RESOLVED");
        recipientState(alertOf(a, "BUDGET:" + sub + ":2026-09-05:2026-10-04"), "SNOOZED");
        // an occurrence whose alert a person dismissed is history too: it must stay with its alert; the others are regenerable
        List<Long> future = jdbc.queryForList("SELECT o.id FROM recurrence_occurrences o WHERE o.account_id = ? AND o.state = 'PLANNED' AND o.scheduled_on >= DATE '2026-12-10' ORDER BY o.scheduled_on", Long.class, a);
        assertThat(future.size()).isGreaterThanOrEqualTo(2);
        long handledOccurrence = future.get(0);
        long plainOccurrence = future.get(1);
        long occAlert = jdbc.queryForObject("INSERT INTO financial_alerts (account_id, kind, source_type, source_id, severity, basis, title, dedup_key, content_hash) VALUES (?, 'RECURRENCE_DUE', 'RECURRENCE', ?, 'INFO', 'CONFIRMED', 'x', ?, 'h') RETURNING id", Long.class, a, handledOccurrence, "OCC:" + handledOccurrence);
        jdbc.update("INSERT INTO financial_alert_recipients (alert_id, account_id, participant_id, state) SELECT ?, account_id, participant_id, 'DISMISSED' FROM account_participants WHERE account_id = ?", occAlert, a);
        long plainAlert = jdbc.queryForObject("INSERT INTO financial_alerts (account_id, kind, source_type, source_id, severity, basis, title, dedup_key, content_hash) VALUES (?, 'RECURRENCE_DUE', 'RECURRENCE', ?, 'INFO', 'CONFIRMED', 'x', ?, 'h') RETURNING id", Long.class, a, plainOccurrence, "OCC:" + plainOccurrence);
        jdbc.update("INSERT INTO financial_alert_recipients (alert_id, account_id, participant_id, state) SELECT ?, account_id, participant_id, 'READ' FROM account_participants WHERE account_id = ?", plainAlert, a);
        List<String> recipientsBefore = jdbc.queryForList("SELECT alert_id || ':' || participant_id || ':' || state FROM financial_alert_recipients WHERE alert_id IN (SELECT id FROM financial_alerts WHERE dedup_key LIKE 'BUDGET:%' AND dedup_key NOT LIKE '%2026-12-01:2026-12-31') OR alert_id = ? ORDER BY 1", String.class, occAlert);

        UniformPreviewView preview = uniform.preview(a, 15);
        RequestIdempotencyContext.set("key-apply-handled-" + a);
        uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()));
        RequestIdempotencyContext.clear();

        // handled: alerts, recipients (state, timestamps) and the occurrence the dismissed alert points to are untouched
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id = ? AND dedup_key IN (?, ?, ?)", Integer.class, a,
                "BUDGET:" + sub + ":2026-11-05:2026-12-04", "BUDGET:" + sub + ":2026-10-05:2026-11-04", "BUDGET:" + sub + ":2026-09-05:2026-10-04")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE id = ?", Integer.class, occAlert)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_occurrences WHERE id = ?", Integer.class, handledOccurrence)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT alert_id || ':' || participant_id || ':' || state FROM financial_alert_recipients WHERE alert_id IN (SELECT id FROM financial_alerts WHERE dedup_key LIKE 'BUDGET:%' AND dedup_key NOT LIKE '%2026-12-01:2026-12-31') OR alert_id = ? ORDER BY 1", String.class, occAlert))
                .isEqualTo(recipientsBefore);
        // regenerable: the unread budget alert of the rewritten window, the unhandled occurrence and its alert
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id = ? AND dedup_key = ?", Integer.class, a, "BUDGET:" + sub + ":2026-12-01:2026-12-31")).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_occurrences WHERE id = ?", Integer.class, plainOccurrence)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE id = ?", Integer.class, plainAlert)).isZero();
        assertThat(preview.staleBudgetAlertsToRemove()).isEqualTo(1);
    }

    @Test
    void thePreviewHashDetectsChangesInRecurrencesAndAlertsEvenWhenTheCountsStayTheSame() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long a = fx.accountId();
        currentUser.as(fx.admin());
        budgets(a, 2026, 10, 2027, 5);
        rule(a, fx.admin(), "Cycle start", "CYCLE", "CYCLE_START", "key-rule-s-" + a);
        alerts.refresh(a);
        long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?, (SELECT id FROM budgets WHERE account_id = ? AND year = 2026 AND month = 12), ?, 'Plan', 1000, 'ACTIVE', 'MANUAL') RETURNING id",
                Long.class, a, a, category(a, "EXPENSE"));
        insertAlert(a, "BUDGET_THRESHOLD", "BUDGET:" + sub + ":2026-11-05:2026-12-04");
        List<Runnable> changes = List.of(
                // same number of regenerable occurrences, different date
                () -> jdbc.update("UPDATE recurrence_occurrences SET scheduled_on = scheduled_on + 1 WHERE id = (SELECT min(id) FROM recurrence_occurrences WHERE account_id = ? AND state = 'PLANNED' AND scheduled_on >= DATE '2026-12-10')", a),
                // same count, different row: one deleted and one inserted
                () -> jdbc.update("UPDATE recurrence_occurrences SET occurrence_key = occurrence_key || 'x', source_hash = 'other' WHERE id = (SELECT max(id) FROM recurrence_occurrences WHERE account_id = ? AND state = 'PLANNED' AND scheduled_on >= DATE '2026-12-10')", a),
                // the rule changes (day_spec, end, state) without touching the occurrences
                () -> jdbc.update("UPDATE recurrence_rules SET day_spec = 'CYCLE_END', version = version + 1 WHERE account_id = ? AND frequency = 'CYCLE'", a),
                () -> jdbc.update("UPDATE recurrence_rules SET end_on = DATE '2027-06-30' WHERE account_id = ? AND frequency = 'CYCLE'", a),
                () -> jdbc.update("UPDATE recurrence_rules SET state = 'PAUSED' WHERE account_id = ? AND frequency = 'CYCLE'", a),
                // the alert keeps being regenerable but its content or its recipients change
                () -> jdbc.update("UPDATE financial_alerts SET content_hash = 'changed' WHERE account_id = ? AND dedup_key LIKE 'BUDGET:%'", a),
                () -> recipientState(alertOf(a, "BUDGET:" + sub + ":2026-11-05:2026-12-04"), "READ"),
                // a person handles the alert: it leaves the regenerable set (count changes 1 -> 0, and the hash with it)
                () -> recipientState(alertOf(a, "BUDGET:" + sub + ":2026-11-05:2026-12-04"), "DISMISSED"));
        int n = 0;
        for (Runnable change : changes) {
            UniformPreviewView preview = uniform.preview(a, 15);
            change.run();
            RequestIdempotencyContext.set("key-hash-rec-" + n++ + "-" + a);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash())))
                    .as("change #%d must make the preview stale", n)
                    .isInstanceOfSatisfying(com.easyfinance.shared.domain.DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_PREVIEW_STALE"));
            RequestIdempotencyContext.clear();
        }
    }


    private void insertAlert(long account, String kind, String dedupKey) {
        long id = jdbc.queryForObject("INSERT INTO financial_alerts (account_id, kind, source_type, severity, basis, title, dedup_key, content_hash) VALUES (?,?, 'BUDGET', 'INFO', 'CONFIRMED', 'x', ?, 'h') RETURNING id", Long.class, account, kind, dedupKey);
        jdbc.update("INSERT INTO financial_alert_recipients (alert_id, account_id, participant_id) SELECT ?, account_id, participant_id FROM account_participants WHERE account_id = ?", id, account);
    }
}
