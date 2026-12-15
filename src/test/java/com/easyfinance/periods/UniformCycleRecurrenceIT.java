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

    private void insertAlert(long account, String kind, String dedupKey) {
        long id = jdbc.queryForObject("INSERT INTO financial_alerts (account_id, kind, source_type, severity, basis, title, dedup_key, content_hash) VALUES (?,?, 'BUDGET', 'INFO', 'CONFIRMED', 'x', ?, 'h') RETURNING id", Long.class, account, kind, dedupKey);
        jdbc.update("INSERT INTO financial_alert_recipients (alert_id, account_id, participant_id) SELECT ?, account_id, participant_id FROM account_participants WHERE account_id = ?", id, account);
    }
}
