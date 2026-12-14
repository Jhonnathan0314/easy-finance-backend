package com.easyfinance.alerts;

import com.easyfinance.alerts.application.response.AlertViews;
import com.easyfinance.alerts.application.usecase.AlertUseCase;
import com.easyfinance.forecasts.application.usecase.ForecastUseCase;
import com.easyfinance.periods.PeriodsITSupport;
import com.easyfinance.periods.domain.PeriodType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-18: V60 recurrence/alert invariants against PostgreSQL/Testcontainers. */
class AlertRecurrenceIT extends PeriodsITSupport {
    @Autowired AlertUseCase alerts;
    @Autowired ForecastUseCase forecasts;
    @Autowired JdbcTemplate jdbc;

    @Test
    void recurrenceReplayAndConcurrentRefreshCreateOneOccurrenceAndOneAlert() throws Exception {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        AlertUseCase.CreateRule command = new AlertUseCase.CreateRule("INCOME", "Ingreso recurrente", new BigDecimal("100"), fx.admin(), null, null, null, "MONTHLY", "DAY_15", LocalDate.of(2026, 12, 15), null, "ef18-recurrence-001");

        AlertViews.RecurrenceRuleView first = alerts.createRule(fx.accountId(), command);
        AlertViews.RecurrenceRuleView replay = alerts.createRule(fx.accountId(), command);
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_rules WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var firstRefresh = pool.submit(() -> alerts.scheduledRefresh());
            var secondRefresh = pool.submit(() -> alerts.scheduledRefresh());
            firstRefresh.get(20, TimeUnit.SECONDS);
            secondRefresh.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }

        int occurrences = jdbc.queryForObject("SELECT COUNT(*) FROM recurrence_occurrences WHERE account_id=?", Integer.class, fx.accountId());
        assertThat(occurrences).isGreaterThan(0);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(occurrences);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alert_recipients WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(occurrences);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id=?", Integer.class, fx.accountId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id=?", Integer.class, fx.accountId())).isZero();
    }

    @Test
    void alertStateIsIndependentPerRecipientAndReaderCannotMutateAnotherParticipant() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        alerts.createRule(fx.accountId(), new AlertUseCase.CreateRule("EXPENSE", "Gasto familiar", new BigDecimal("50"), null, null, null, null, "MONTHLY", "DAY_01", LocalDate.of(2026, 12, 1), null, "ef18-family-001"));
        alerts.refresh(fx.accountId());

        AlertViews.Page<AlertViews.AlertView> adminPage = alerts.alerts(fx.accountId(), "UNREAD", 0, 25);
        assertThat(adminPage.items()).isNotEmpty();
        long alertId = adminPage.items().getFirst().id();
        currentUser.as(fx.member());
        alerts.changeAlert(fx.accountId(), alertId, "READ");
        assertThat(alerts.refresh(fx.accountId())).filteredOn(alert -> alert.id() == alertId).singleElement().satisfies(alert -> {
            assertThat(alert.participantId()).isEqualTo(fx.member());
            assertThat(alert.state()).isEqualTo("READ");
        });
        assertThat(alerts.alerts(fx.accountId(), "READ", 0, 25).items()).isNotEmpty();
        currentUser.as(fx.admin());
        assertThat(alerts.alerts(fx.accountId(), "UNREAD", 0, 25).items()).isNotEmpty();
    }

    @Test
    void refreshReturnsOnlyAlertsVisibleToTheCurrentParticipant() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        alerts.createRule(fx.accountId(), new AlertUseCase.CreateRule("INCOME", "Privada", new BigDecimal("40"), fx.admin(), null, null, null, "MONTHLY", "DAY_15", LocalDate.of(2026, 12, 15), null, "ef18-private-refresh"));
        assertThat(alerts.refresh(fx.accountId())).isNotEmpty();
        currentUser.as(fx.member());
        assertThat(alerts.refresh(fx.accountId())).isEmpty();
        assertThat(alerts.alerts(fx.accountId(), null, 0, 25).items()).isEmpty();
    }

    @Test
    void recurrenceWithMatchingCategoryParticipantAndPeriodIsCoveredOnceByEffectiveBudget() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long expenseCategory = category(fx.accountId(), "EXPENSE");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), expenseCategory, paymentMethod, fx.admin(), 100, "2026-12-05");
        long budget = jdbc.queryForObject("INSERT INTO budgets(account_id,year,month,name,status,period_type,period_start,period_end) VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), 2026, 12, "Presupuesto recurrente", "ACTIVE", "CALENDAR_MONTH", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        jdbc.update("INSERT INTO sub_budgets(account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type,participant_id,category_scope) VALUES(?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), budget, expenseCategory, "Línea recurrente", new BigDecimal("200"), BigDecimal.ZERO, "ACTIVE", "MANUAL", fx.admin(), "EXACT");
        alerts.createRule(fx.accountId(), new AlertUseCase.CreateRule("EXPENSE", "Gasto presupuestado", new BigDecimal("100"), fx.admin(), expenseCategory, null, null, "MONTHLY", "DAY_15", LocalDate.of(2026, 12, 15), null, "ef18-budget-match"));
        alerts.refresh(fx.accountId());
        var period = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null).periods().getFirst();
        assertThat(period.estimated().consumption().value()).isEqualByComparingTo("100");
        assertThat(period.warnings()).contains("RECURRENCE_BUDGET_SOURCE_DEDUPLICATED");
    }

    @Test
    void recurrenceUnderDescendantBudgetUsesOnlyThatLinePendingBalance() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long root = category(fx.accountId(), "EXPENSE");
        long child = jdbc.queryForObject("INSERT INTO categories(account_id,parent_category_id,name,normalized_name,type,status) VALUES(?,?,?,?,?,'ACTIVE') RETURNING id", Long.class,
                fx.accountId(), root, "Subcategoría recurrente", "sub-rec-" + fx.accountId(), "EXPENSE");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), child, paymentMethod, fx.admin(), 100, "2026-12-05");
        long budget = jdbc.queryForObject("INSERT INTO budgets(account_id,year,month,name,status,period_type,period_start,period_end) VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), 2026, 12, "Presupuesto descendiente", "ACTIVE", "CALENDAR_MONTH", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        jdbc.update("INSERT INTO sub_budgets(account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type,participant_id,category_scope) VALUES(?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), budget, root, "Línea raíz", new BigDecimal("200"), BigDecimal.ZERO, "ACTIVE", "MANUAL", fx.admin(), "DESCENDANTS");
        alerts.createRule(fx.accountId(), new AlertUseCase.CreateRule("EXPENSE", "Gasto descendiente", new BigDecimal("100"), fx.admin(), child, null, null, "MONTHLY", "DAY_15", LocalDate.of(2026, 12, 15), null, "ef18-budget-descendant"));
        alerts.refresh(fx.accountId());
        var period = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.CALENDAR_MONTH, null, LocalDate.of(2026, 12, 10), null, null, null, null).periods().getFirst();
        assertThat(period.estimated().consumption().value()).isEqualByComparingTo("100");
        assertThat(period.warnings()).contains("RECURRENCE_BUDGET_SOURCE_DEDUPLICATED");
    }

    @Test
    void confirmedRecurrenceIsAtomicAndLeavesForecastWithoutThePendingOccurrence() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "INCOME");
        long financialAccount = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind,owner_participant_id) VALUES(?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), "Cuenta recurrencia", "cuenta-recurrencia-" + fx.accountId(), "BANK_ACCOUNT", fx.admin());
        AlertUseCase.CreateRule command = new AlertUseCase.CreateRule("INCOME", "Cobro recurrente", new BigDecimal("125"), fx.admin(), category, null, financialAccount, "MONTHLY", "DAY_11", LocalDate.of(2026, 12, 11), null, "ef18-confirm-001");
        alerts.createRule(fx.accountId(), command);
        alerts.refresh(fx.accountId());
        long occurrence = jdbc.queryForObject("SELECT id FROM recurrence_occurrences WHERE account_id=? ORDER BY id LIMIT 1", Long.class, fx.accountId());
        BigDecimal pending = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM recurrence_occurrences WHERE account_id=? AND state IN ('PLANNED','DUE')", BigDecimal.class, fx.accountId());
        assertThat(pending).isGreaterThanOrEqualTo(new BigDecimal("125"));
        BigDecimal projectedBefore = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.FINANCIAL_CYCLE, null, LocalDate.of(2026, 12, 10), null, null, null, null).periods().stream().map(p -> p.estimated().income().value()).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(projectedBefore).isGreaterThanOrEqualTo(new BigDecimal("125"));

        Long income = alerts.confirm(fx.accountId(), occurrence, "ef18-confirm-occ-001");

        assertThat(income).isPositive();
        assertThat(jdbc.queryForObject("SELECT state FROM recurrence_occurrences WHERE account_id=? AND id=?", String.class, fx.accountId(), occurrence)).isEqualTo("CONFIRMED_EXTERNALLY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id=? AND id=?", Integer.class, fx.accountId(), income)).isEqualTo(1);
        BigDecimal pendingAfter = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM recurrence_occurrences WHERE account_id=? AND state IN ('PLANNED','DUE')", BigDecimal.class, fx.accountId());
        assertThat(pendingAfter).isEqualByComparingTo(pending.subtract(new BigDecimal("125")));
        BigDecimal projectedAfter = forecasts.forecast(fx.accountId(), "BASE", 3, PeriodType.FINANCIAL_CYCLE, null, LocalDate.of(2026, 12, 10), null, null, null, null).periods().stream().map(p -> p.estimated().income().value()).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(projectedAfter).isEqualByComparingTo(projectedBefore.subtract(new BigDecimal("125")));
    }

    @Test
    void confirmingAlreadyConfirmedOccurrenceWithAnotherKeyReplaysWithoutSecondMovementOrAudit() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "INCOME");
        long financialAccount = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind,owner_participant_id) VALUES(?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Cuenta replay", "cuenta-replay-" + fx.accountId(), "BANK_ACCOUNT", fx.admin());
        alerts.createRule(fx.accountId(), new AlertUseCase.CreateRule("INCOME", "Replay", new BigDecimal("70"), fx.admin(), category, null, financialAccount, "MONTHLY", "DAY_11", LocalDate.of(2026, 12, 11), null, "ef18-replay-rule-001"));
        alerts.refresh(fx.accountId());
        long occurrence = jdbc.queryForObject("SELECT id FROM recurrence_occurrences WHERE account_id=? ORDER BY id LIMIT 1", Long.class, fx.accountId());
        Long first = alerts.confirm(fx.accountId(), occurrence, "ef18-replay-a");
        Long replay = alerts.confirm(fx.accountId(), occurrence, "ef18-replay-b");
        assertThat(replay).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id=?", Integer.class, fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id=? AND event_type='RECURRENCE_CONFIRMED'", Integer.class, fx.accountId())).isEqualTo(1);
    }

    @Test
    void debtAndReceivableConnectorsRespectEvidenceAndDeduplicateOnRefresh() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        LocalDate due = LocalDate.now(java.time.ZoneId.of("America/Bogota")).plusDays(1);
        jdbc.update("INSERT INTO debts(account_id,participant_id,source_type,name,total_amount,scheduled_total_amount,remaining_amount,installment_count,installment_amount,start_date,end_date) VALUES(?,?,?,?,?,?,?,?,?,?,?)", fx.accountId(), fx.admin(), "MANUAL", "Deuda prueba", new BigDecimal("300"), new BigDecimal("300"), new BigDecimal("300"), 3, new BigDecimal("100"), due.minusMonths(2), due);
        long counterparty = jdbc.queryForObject("INSERT INTO counterparties(account_id,name,normalized_name,status) VALUES(?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Cliente prueba", "cliente-prueba-" + fx.accountId(), "ACTIVE");
        jdbc.update("INSERT INTO receivables(account_id,counterparty_id,owner_participant_id,name,state,opening_principal,disbursed_principal_registered,recovered_principal_registered,interest_collected_registered,principal_outstanding) VALUES(?,?,?,?,?,?,?,?,?,?)", fx.accountId(), counterparty, fx.admin(), "Cobro prueba", "ACTIVE", new BigDecimal("200"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200"));
        alerts.refresh(fx.accountId());
        alerts.refresh(fx.accountId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id=? AND kind='DEBT_DUE'", Integer.class, fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id=? AND kind='RECEIVABLE_OUTSTANDING'", Integer.class, fx.accountId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT basis FROM financial_alerts WHERE account_id=? AND kind='RECEIVABLE_OUTSTANDING'", String.class, fx.accountId())).isEqualTo("UNKNOWN");
    }

    @Test
    void cardBudgetProjectFundAndGoalConnectorsAreGeneratedOnce() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        LocalDate due = LocalDate.now(java.time.ZoneId.of("America/Bogota")).plusDays(1);
        long expenseCategory = category(fx.accountId(), "EXPENSE");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), expenseCategory, paymentMethod, fx.admin(), 100, due.toString());
        long financialAccount = jdbc.queryForObject("INSERT INTO financial_accounts(account_id,name,normalized_name,kind,owner_participant_id) VALUES(?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Tarjeta prueba", "tarjeta-prueba-" + fx.accountId(), "CREDIT_CARD", fx.admin());
        jdbc.update("INSERT INTO card_statements(account_id,financial_account_id,period_start,cut_date,due_date,statement_total,payment_total,minimum_payment,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?,?,?,?)", fx.accountId(), financialAccount, due.minusMonths(1), due.minusDays(2), due, new BigDecimal("250"), new BigDecimal("250"), new BigDecimal("25"), "ef18-card-001", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        int year = due.getYear(), month = due.getMonthValue();
        long budget = jdbc.queryForObject("INSERT INTO budgets(account_id,year,month,name,status,period_type,period_start,period_end) VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), year, month, "Presupuesto prueba", "ACTIVE", "CALENDAR_MONTH", due.withDayOfMonth(1), due.withDayOfMonth(1).plusMonths(1).minusDays(1));
        jdbc.update("INSERT INTO sub_budgets(account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type,participant_id,category_scope) VALUES(?,?,?,?,?,?,?,?,?,?)", fx.accountId(), budget, expenseCategory, "Línea prueba", new BigDecimal("100"), new BigDecimal("100"), "ACTIVE", "MANUAL", null, "EXACT");
        long project = jdbc.queryForObject("INSERT INTO projects(account_id,name,state,scope,idempotency_key,request_hash) VALUES(?,?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Proyecto prueba", "ACTIVE", "FAMILY", "ef18-project-001", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        long line = jdbc.queryForObject("INSERT INTO project_budget_lines(account_id,project_id,category_id,name,planned_amount,status,line_type,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), project, expenseCategory, "Línea proyecto", new BigDecimal("100"), "ACTIVE", "DIRECT", "ef18-project-line-001", "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");
        jdbc.update("INSERT INTO project_commitments(account_id,project_id,budget_line_id,description,expected_amount,expected_date,status,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?,?,?)", fx.accountId(), project, line, "Compromiso prueba", new BigDecimal("100"), due, "PLANNED", "ef18-project-commit-001", "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd");
        long fund = jdbc.queryForObject("INSERT INTO funds(account_id,name,normalized_name,kind,scope,target_amount,target_date,target_date_precision,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Fondo prueba", "fondo-prueba-" + fx.accountId(), "FUTURE_EXPENSE", "FAMILY", new BigDecimal("1000"), due, "EXACT", "ef18-fund-001", "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee");
        jdbc.update("INSERT INTO fund_goal_profiles(account_id,fund_id,purpose,priority,goal_state,idempotency_key,request_hash) VALUES(?,?,?,?,?,?,?)", fx.accountId(), fund, "Meta prueba", "HIGH", "ACTIVE", "ef18-goal-001", "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff");
        alerts.refresh(fx.accountId());
        alerts.refresh(fx.accountId());
        for (String kind : List.of("CARD_DUE", "BUDGET_THRESHOLD", "PROJECT_THRESHOLD", "GOAL_CONTRIBUTION")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_alerts WHERE account_id=? AND kind=?", Integer.class, fx.accountId(), kind)).as(kind).isEqualTo(1);
        }
    }
}
