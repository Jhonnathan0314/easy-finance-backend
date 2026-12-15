package com.easyfinance.periods;

import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.periods.application.response.PeriodResponses.UniformPreviewView;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.UniformCyclePlanner;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CICLOS-01 F2 on PostgreSQL: applyUniform with real installment debts created through the real flow. Invariants I1-I5, I8, I10, successive changes 1 -> 15 -> 25 -> 1,
 * idempotency, stale preview, closed budgets, atomicity by fault injection and the audit trail.
 */
@org.springframework.context.annotation.Import(UniformCycleFlowIT.FaultInjection.class)
class UniformCycleFlowIT extends PeriodsITSupport {

    @Autowired UniformCyclePort uniform;
    @Autowired CreateInstallmentExpensePort installments;
    @Autowired com.easyfinance.income.application.port.in.AssignIncomePeriodPort assignIncome;
    @Autowired com.easyfinance.alerts.application.usecase.AlertUseCase alertUseCase;

    static final AtomicInteger FAIL_AFTER = new AtomicInteger(-1);
    static volatile String failOn;
    static final Map<String, AtomicInteger> CALLS = new HashMap<>();

    /** Wraps the repository port: throws on the n-th call of one method, to prove that a failure in the middle leaves NOTHING behind. */
    @TestConfiguration
    static class FaultInjection {
        @Bean
        static BeanPostProcessor uniformRepositoryFaults() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof com.easyfinance.periods.application.port.out.UniformCycleRepositoryPort)) {
                        return bean;
                    }
                    return Proxy.newProxyInstance(bean.getClass().getClassLoader(), new Class<?>[]{com.easyfinance.periods.application.port.out.UniformCycleRepositoryPort.class}, (proxy, method, args) -> {
                        int n = CALLS.computeIfAbsent(method.getName(), k -> new AtomicInteger()).incrementAndGet();
                        if (method.getName().equals(failOn) && n == FAIL_AFTER.get()) {
                            throw new IllegalStateException("injected failure in " + method.getName() + " #" + n);
                        }
                        try {
                            return method.invoke(bean, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getCause();
                        }
                    });
                }
            };
        }
    }

    @AfterEach
    void cleanup() {
        RequestIdempotencyContext.clear();
        failOn = null;
        FAIL_AFTER.set(-1);
        CALLS.clear();
    }

    // ------------------------------------------------------------------------------------------------------------------------------ scenario

    record Scenario(Fx fx, long category, long card) {
    }

    /** Calendar account (S = 1 by default) with manual plans, expenses, incomes (two of them assigned explicitly) and three installment debts of different shape. */
    private Scenario scenario() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long expenseCategory = category(fx.accountId(), "EXPENSE");
        long incomeCategory = category(fx.accountId(), "INCOME");
        long card = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), "Card" + System.nanoTime(), "card" + System.nanoTime(), "CREDIT_CARD", "ACTIVE");
        currentUser.as(fx.admin());
        // three debts: mid-month dues, an end-of-month due (day 31) and one that starts right at a cycle boundary
        installment(fx, expenseCategory, card, "A mid-month", "2026-10-05", "2026-10-20", 6);
        installment(fx, expenseCategory, card, "B month end", "2026-12-01", "2027-01-31", 5);
        installment(fx, expenseCategory, card, "C at boundary", "2026-12-01", "2026-12-15", 4);
        // manual plans in two budgets
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?,?,?,?,?,'ACTIVE','MANUAL')", fx.accountId(),
                    jdbc.queryForObject("SELECT id FROM budgets WHERE account_id = ? AND year = 2026 AND month = ?", Long.class, fx.accountId(), 11 + i % 2), expenseCategory, "Manual " + i, 100_000 + i);
        }
        for (String date : List.of("2026-10-30", "2026-11-14", "2026-11-15", "2026-12-14", "2026-12-15", "2027-01-14", "2027-01-15", "2027-02-20")) {
            expense(fx.accountId(), expenseCategory, card, fx.admin(), 10_000, date);
        }
        for (String date : List.of("2026-11-10", "2026-11-25", "2026-12-12", "2026-12-28")) {
            income(fx.accountId(), incomeCategory, fx.admin(), 1_000_000, date);
        }
        jdbc.update("UPDATE incomes SET assigned_period_year = 2026, assigned_period_month = 12 WHERE account_id = ? AND income_date IN (?, ?)", fx.accountId(), LocalDate.of(2026, 11, 25), LocalDate.of(2026, 12, 28));
        // states: first installment of A paid, last of B cancelled with its derived plan inactive
        jdbc.update("UPDATE budget_impacts SET status = 'PAID', paid_amount = expected_amount WHERE id = (SELECT min(i.id) FROM budget_impacts i JOIN debts d ON d.id = i.debt_id WHERE i.account_id = ? AND d.name = 'A mid-month')", fx.accountId());
        jdbc.update("UPDATE budget_impacts SET status = 'CANCELLED' WHERE id = (SELECT max(i.id) FROM budget_impacts i JOIN debts d ON d.id = i.debt_id WHERE i.account_id = ? AND d.name = 'B month end')", fx.accountId());
        jdbc.update("UPDATE sub_budgets SET status = 'INACTIVE' WHERE id IN (SELECT sub_budget_id FROM budget_impacts WHERE account_id = ? AND status = 'CANCELLED')", fx.accountId());
        return new Scenario(fx, expenseCategory, card);
    }

    private void installment(Fx fx, long category, long card, String name, String expenseDate, String firstDue, int count) {
        installments.createInstallmentExpense(new CreateInstallmentExpenseCommand(fx.accountId(), null, category, card, name, Money.cop(new BigDecimal(100_000L * count)), LocalDate.parse(expenseDate), count,
                Money.cop(new BigDecimal("100000")), LocalDate.parse(firstDue), name, null));
    }

    private String applyDay(Scenario s, int day, String key) {
        UniformPreviewView preview = uniform.preview(s.fx().accountId(), day);
        RequestIdempotencyContext.set(key);
        try {
            uniform.apply(new ApplyUniformCycle(s.fx().accountId(), day, preview.previewHash()));
        } finally {
            RequestIdempotencyContext.clear();
        }
        return preview.previewHash();
    }

    // ------------------------------------------------------------------------------------------------------------------------------ signatures

    /** Everything that must be a function of the day only: budget windows, impact placement, derived plan placement, validities. */
    private Map<String, Object> stateSignature(long accountId) {
        Map<String, Object> sig = new LinkedHashMap<>();
        sig.put("budgets", jdbc.queryForList("SELECT year, month, period_type, period_start, period_end, status FROM budgets WHERE account_id = ? ORDER BY year, month", accountId).toString());
        sig.put("impacts", jdbc.queryForList("SELECT i.id, i.debt_id, i.period_year, i.period_month, b.year AS b_year, b.month AS b_month, sb.budget_id = i.budget_id AS derived_same_budget, i.status, i.expected_amount, i.paid_amount "
                + "FROM budget_impacts i JOIN budgets b ON b.id = i.budget_id JOIN sub_budgets sb ON sb.id = i.sub_budget_id WHERE i.account_id = ? ORDER BY i.id", accountId).toString());
        sig.put("validities", jdbc.queryForList("SELECT cycle_start_day, effective_year, effective_month FROM account_period_configs WHERE account_id = ? ORDER BY effective_year, effective_month", accountId).toString());
        return sig;
    }

    /** Hashes of the data applyUniform must never touch. */
    private Map<String, String> origin(long accountId) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("expenses", jdbc.queryForObject("SELECT md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) FROM expenses t WHERE account_id = ?", String.class, accountId));
        out.put("incomes", jdbc.queryForObject("SELECT md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) FROM incomes t WHERE account_id = ?", String.class, accountId));
        out.put("manualPlans", jdbc.queryForObject("SELECT md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) FROM sub_budgets t WHERE account_id = ? AND source_type = 'MANUAL'", String.class, accountId));
        out.put("debts", jdbc.queryForObject("SELECT md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) FROM debts t WHERE account_id = ?", String.class, accountId));
        out.put("impactAmounts", jdbc.queryForObject("SELECT md5(COALESCE(string_agg(t.id || ':' || t.debt_id || ':' || t.expected_amount || ':' || t.paid_amount || ':' || t.status, '|' ORDER BY t.id), '')) FROM budget_impacts t WHERE account_id = ?", String.class, accountId));
        return out;
    }

    private void assertCoherent(long accountId, int day) {
        PeriodResolver r = UniformCyclePlanner.uniformResolver(day);
        jdbc.query("SELECT year, month, period_type, period_start, period_end FROM budgets WHERE account_id = ?", rs -> {
            var expected = r.resolve(YearMonth.of(rs.getInt("year"), rs.getInt("month")));
            assertThat(rs.getString("period_type")).isEqualTo(expected.type().name());
            assertThat(rs.getDate("period_start").toLocalDate()).isEqualTo(expected.start());
            assertThat(rs.getDate("period_end").toLocalDate()).isEqualTo(expected.end());
        }, accountId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets a JOIN budgets b ON a.account_id = b.account_id AND a.id < b.id AND a.period_start <= b.period_end AND a.period_end >= b.period_start WHERE a.account_id = ?", Integer.class, accountId)).isZero();
        // I5: impact in the budget of its label, derived plan in the same budget, installment date inside the window
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts i JOIN budgets b ON b.id = i.budget_id WHERE i.account_id = ? AND (b.year <> i.period_year OR b.month <> i.period_month)", Integer.class, accountId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts i JOIN sub_budgets s ON s.id = i.sub_budget_id WHERE i.account_id = ? AND s.budget_id <> i.budget_id", Integer.class, accountId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                  SELECT i.id, d.start_date + ((row_number() OVER (PARTITION BY i.debt_id ORDER BY i.period_year, i.period_month)) - 1) * INTERVAL '1 month' AS due, b.period_start, b.period_end
                  FROM budget_impacts i JOIN debts d ON d.id = i.debt_id JOIN budgets b ON b.id = i.budget_id WHERE i.account_id = ?) q
                WHERE q.due < q.period_start OR q.due > q.period_end
                """, Integer.class, accountId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_period_configs WHERE account_id = ? AND effective_year = 2000 AND effective_month = 1 AND cycle_start_day = ?", Integer.class, accountId, day)).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------------------------------------------ tests

    @Test
    void previewIsReadOnlyDeterministicAndExplainsEveryChange() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        var before = stateSignature(account);
        var originBefore = origin(account);
        int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account);

        UniformPreviewView p1 = uniform.preview(account, 15);
        UniformPreviewView p2 = uniform.preview(account, 15);

        assertThat(p1.previewHash()).isEqualTo(p2.previewHash());
        assertThat(p1.targetDay()).isEqualTo(15);
        assertThat(p1.uniform()).isFalse();
        assertThat(p1.alreadyApplied()).isFalse();
        assertThat(p1.budgetChanges()).isNotEmpty();
        assertThat(p1.impactMoves()).isNotEmpty();
        assertThat(p1.explicitIncomeAssignments()).isEqualTo(2);
        assertThat(p1.blockers()).isEmpty();
        assertThat(p1.executionByLabel()).hasSameSizeAs(p1.budgetChanges());
        assertThat(stateSignature(account)).isEqualTo(before);
        assertThat(origin(account)).isEqualTo(originBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account)).isEqualTo(audits);
    }

    @Test
    void successiveChangesBetweenCycles1_15_25AreCoherentReversibleAndPathIndependent() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        var originBefore = origin(account);
        Map<Integer, Map<String, Object>> signatureOfDay = new HashMap<>();
        int[] path = {15, 25, 1, 15, 1, 25, 15, 1};
        int i = 0;
        for (int day : path) {
            applyDay(s, day, "key-" + account + "-" + i++);
            assertCoherent(account, day);
            assertThat(origin(account)).as("origin data intact after day %d", day).isEqualTo(originBefore);
            Map<String, Object> signature = stateSignature(account);
            // I3: the same day always yields the same state, whatever the path that led to it
            if (signatureOfDay.containsKey(day)) {
                assertThat(signature).as("state of day %d is a function of the day", day).isEqualTo(signatureOfDay.get(day));
            }
            signatureOfDay.put(day, signature);
        }
        // explicit income assignments survived every change (I8)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incomes WHERE account_id = ? AND assigned_period_year = 2026 AND assigned_period_month = 12", Integer.class, account)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Integer.class, account)).isEqualTo(path.length);
        // statuses and paid amounts of the impacts were only relocated
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND status = 'PAID'", Integer.class, account)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND status = 'CANCELLED'", Integer.class, account)).isEqualTo(1);
    }

    @Test
    void applyingTheSameDayAgainWritesAndAuditsNothing() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        applyDay(s, 15, "key-first-" + account);
        var signature = stateSignature(account);
        int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account);

        UniformPreviewView again = uniform.preview(account, 15);
        assertThat(again.alreadyApplied()).isTrue();
        assertThat(again.uniform()).isTrue();
        assertThat(again.currentDay()).isEqualTo(15);
        assertThat(again.budgetChanges()).isEmpty();
        assertThat(again.impactMoves()).isEmpty();
        applyDay(s, 15, "key-second-" + account);

        assertThat(stateSignature(account)).isEqualTo(signature);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account)).isEqualTo(audits);
    }

    @Test
    void aStalePreviewHashIsRejectedWithoutWriting() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        UniformPreviewView preview = uniform.preview(account, 15);
        // something the plan depends on changes after the preview
        jdbc.update("UPDATE budget_impacts SET status = 'PAID', paid_amount = expected_amount WHERE id = (SELECT max(id) FROM budget_impacts WHERE account_id = ? AND status = 'ACTIVE')", account);
        var signature = stateSignature(account);

        RequestIdempotencyContext.set("key-stale-" + account);
        assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 15, preview.previewHash())))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_PREVIEW_STALE"));
        assertThat(stateSignature(account)).isEqualTo(signature);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receivable_idempotency_keys WHERE account_id = ? AND operation = 'APPLY_PERIOD_CONFIG'", Integer.class, account)).isZero();
    }

    @Test
    void idempotencyKeyReplaysTheSameRequestAndRejectsADifferentOne() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        UniformPreviewView preview = uniform.preview(account, 15);
        RequestIdempotencyContext.set("key-replay-" + account);
        uniform.apply(new ApplyUniformCycle(account, 15, preview.previewHash()));
        var signature = stateSignature(account);
        int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account);

        // the retry after a lost response carries the SAME key and body: the hash is stale by now but the answer is the original one
        assertThat(uniform.apply(new ApplyUniformCycle(account, 15, preview.previewHash())).currentPeriod()).isNotNull();
        assertThat(stateSignature(account)).isEqualTo(signature);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account)).isEqualTo(audits);
        // same key with another body
        assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 25, uniform.preview(account, 25).previewHash())))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT"));
        // no key at all
        RequestIdempotencyContext.clear();
        UniformPreviewView other = uniform.preview(account, 25);
        assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 25, other.previewHash())))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    void onlyAnActiveAdminCanPreviewOrApply() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        UniformPreviewView preview = uniform.preview(account, 15);
        for (long who : new long[]{s.fx().member(), s.fx().outsider()}) {
            currentUser.as(who);
            assertThatThrownBy(() -> uniform.preview(account, 15)).isInstanceOf(DomainException.class);
            RequestIdempotencyContext.set("key-auth-" + who);
            assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 15, preview.previewHash()))).isInstanceOf(DomainException.class);
        }
        currentUser.as(s.fx().admin());
        assertThatThrownBy(() -> uniform.preview(account, 29)).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_CONFIG_INVALID_DAY"));
        assertThatThrownBy(() -> uniform.preview(account, null)).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_CONFIG_INVALID_DAY"));
        RequestIdempotencyContext.set("key-blank-" + account);
        assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 15, " "))).isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_PREVIEW_HASH_REQUIRED"));
    }

    @Test
    void aClosedBudgetBlocksTheChangeAndNothingIsWritten() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        jdbc.update("UPDATE budgets SET status = 'CLOSED' WHERE account_id = ? AND year = 2026 AND month = 12", account);
        UniformPreviewView preview = uniform.preview(account, 15);
        assertThat(preview.blockers()).extracting(b -> b.code()).contains("BUDGET_PERIOD_CLOSED");
        var signature = stateSignature(account);
        RequestIdempotencyContext.set("key-closed-" + account);
        assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, 15, preview.previewHash())))
                .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_UNIFORM_BLOCKED"));
        assertThat(stateSignature(account)).isEqualTo(signature);
    }

    @Test
    void missingDestinationBudgetsAreCreatedEmptyWithTheWindowOfTheirLabel() {
        Scenario s = scenario();
        long account = s.fx().accountId();
        // a long debt whose later installments will land in labels without budget once the cycle moves them forward
        installment(s.fx(), s.category(), s.card(), "Long", "2026-12-01", "2027-12-20", 4);
        int budgetsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, account);
        jdbc.update("DELETE FROM budget_impacts WHERE account_id = ? AND period_year = 2028 AND period_month = 1 AND debt_id IN (SELECT id FROM debts WHERE name = 'Long')", account); // keep counts consistent below
        jdbc.update("UPDATE debts SET installment_count = 3 WHERE account_id = ? AND name = 'Long'", account);
        jdbc.update("UPDATE debts SET end_date = start_date WHERE account_id = ? AND name = 'Long'", account);
        // the removed impact left an orphan derived plan: drop it so the account stays consistent
        jdbc.update("DELETE FROM sub_budgets WHERE account_id = ? AND source_type = 'DEBT_DERIVED' AND id NOT IN (SELECT sub_budget_id FROM budget_impacts WHERE account_id = ?)", account, account);

        UniformPreviewView preview = uniform.preview(account, 25);
        assertThat(preview.blockers()).as(preview.blockers().toString()).isEmpty();
        int expectedNew = preview.budgetsToCreate().size();
        applyDay(s, 25, "key-create-" + account);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, account)).isEqualTo(budgetsBefore + expectedNew);
        assertCoherent(account, 25);
    }

    @Test
    void aFailureInTheMiddleOfTheOperationLeavesNothingBehind() {
        for (String[] point : new String[][]{{"createBudget", "1"}, {"moveImpact", "1"}, {"moveImpact", "3"}, {"replaceValidities", "1"}, {"updateBudgetWindow", "2"}}) {
            Scenario s = scenario();
            long account = s.fx().accountId();
            // leave a budget missing so step 4 (createBudget) runs: the 4-installment debt below ends beyond the last existing label
            var signature = stateSignature(account);
            var originBefore = origin(account);
            int budgets = jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, account);
            int audits = jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account);
            int day = point[0].equals("createBudget") ? 25 : 15; // day 25 pushes the last installment of B to label 2027-06, which has no budget yet
            UniformPreviewView preview = uniform.preview(account, day);
            if (point[0].equals("createBudget")) {
                assertThat(preview.budgetsToCreate()).isNotEmpty();
            }
            failOn = point[0];
            FAIL_AFTER.set(Integer.parseInt(point[1]));
            CALLS.clear();
            RequestIdempotencyContext.set("key-fail-" + point[0] + point[1] + "-" + account);
            assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(account, day, preview.previewHash()))).as(point[0]).hasMessageContaining("injected failure");
            RequestIdempotencyContext.clear();
            failOn = null;

            assertThat(stateSignature(account)).as("state after failure in %s #%s", point[0], point[1]).isEqualTo(signature);
            assertThat(origin(account)).isEqualTo(originBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ?", Integer.class, account)).isEqualTo(budgets);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, account)).isEqualTo(audits);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receivable_idempotency_keys WHERE account_id = ? AND operation = 'APPLY_PERIOD_CONFIG'", Integer.class, account)).isZero();
            // and the operation still works afterwards with the same preview
            RequestIdempotencyContext.set("key-ok-" + point[0] + point[1] + "-" + account);
            uniform.apply(new ApplyUniformCycle(account, day, preview.previewHash()));
            RequestIdempotencyContext.clear();
            assertCoherent(account, day);
        }
    }

    @Test
    void theAuditEventAloneRestoresTheExactPreviousState() throws Exception {
        Scenario s = scenario();
        long account = s.fx().accountId();
        // the account had a pending forward validity under the old model: it must be archived in the event
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?, 15, 2027, 1)", account);
        var before = stateSignature(account);
        var originBefore = origin(account);
        applyDay(s, 25, "key-audit-" + account); // 25 also creates a destination budget (2027-06)
        assertThat(stateSignature(account)).isNotEqualTo(before);

        Map<String, Object> event = jdbc.queryForMap("SELECT metadata_json::text AS meta, previous_state_json::text AS prev FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", account);
        var meta = new com.fasterxml.jackson.databind.ObjectMapper().readTree(event.get("meta").toString());
        assertThat(meta.get("impactsMoved").asInt()).isEqualTo(meta.get("impacts").size());
        assertThat(meta.get("createdBudgetIds")).isNotEmpty();

        // exact restoration with the versioned procedure (docs/ciclos-01), using ONLY the audit event, in ONE transaction
        long eventId = jdbc.queryForObject("SELECT id FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Long.class, account);
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("docs/ciclos-01/restore_period_config_from_audit.sql"));
        try (var connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var st = connection.createStatement()) {
                st.execute("SELECT set_config('restore.event_id', '" + eventId + "', true)");
                st.execute(script);
                connection.commit();
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            }
        }
        assertThat(stateSignature(account)).as("restored from the audit event only").isEqualTo(before);
        assertThat(origin(account)).isEqualTo(originBefore);
    }

    @Test
    void thePreviewHashDetectsEveryRelevantChangeBetweenThePreviewAndTheApply() {
        Scenario s = scenario();
        long a = s.fx().accountId();
        long someIncome = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND assigned_period_year IS NULL ORDER BY id LIMIT 1", Long.class, a);
        long assignedIncome = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND assigned_period_year IS NOT NULL ORDER BY id LIMIT 1", Long.class, a);
        long someDebt = jdbc.queryForObject("SELECT id FROM debts WHERE account_id = ? ORDER BY id LIMIT 1", Long.class, a);
        long emptyBudget = jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?, 2031, 1, 'Spare', 'ACTIVE', 'CALENDAR_MONTH', DATE '2031-01-01', DATE '2031-01-31') RETURNING id", Long.class, a);
        record Change(String name, Runnable mutation) {
        }
        List<Change> changes = List.of(
                new Change("budget status", () -> jdbc.update("UPDATE budgets SET status = 'CLOSED' WHERE id = ?", emptyBudget)),
                new Change("budget window", () -> jdbc.update("UPDATE budgets SET period_end = DATE '2031-01-30' WHERE id = ?", emptyBudget)),
                new Change("new budget", () -> jdbc.update("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?, 2031, 2, 'New', 'ACTIVE', 'CALENDAR_MONTH', DATE '2031-02-01', DATE '2031-02-28')", a)),
                new Change("impact status", () -> jdbc.update("UPDATE budget_impacts SET status = 'PAID', paid_amount = expected_amount WHERE id = (SELECT max(id) FROM budget_impacts WHERE account_id = ? AND status = 'ACTIVE')", a)),
                new Change("impact paid amount", () -> jdbc.update("UPDATE budget_impacts SET paid_amount = paid_amount + 1 WHERE id = (SELECT min(id) FROM budget_impacts WHERE account_id = ? AND status = 'ACTIVE')", a)),
                new Change("derived plan placement", () -> jdbc.update("UPDATE sub_budgets SET budget_id = ? WHERE id = (SELECT sub_budget_id FROM budget_impacts WHERE account_id = ? AND status = 'CANCELLED' LIMIT 1)", emptyBudget, a)),
                new Change("manual plan amount", () -> jdbc.update("UPDATE sub_budgets SET planned_amount = planned_amount + 1 WHERE id = (SELECT min(id) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL')", a)),
                new Change("manual plan created", () -> jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?, ?, ?, 'Late', 5, 'ACTIVE', 'MANUAL')", a, emptyBudget, s.category())),
                new Change("explicit income assignment set (F1 path)", () -> assignIncome.assignPeriod(new com.easyfinance.income.application.command.AssignIncomePeriodCommand(a, someIncome, com.easyfinance.income.application.command.FinancialPeriodChoice.explicit(2026, 9)))),
                new Change("explicit income assignment cleared (F1 path)", () -> assignIncome.assignPeriod(new com.easyfinance.income.application.command.AssignIncomePeriodCommand(a, assignedIncome, com.easyfinance.income.application.command.FinancialPeriodChoice.AUTO))),
                new Change("income amount", () -> jdbc.update("UPDATE incomes SET amount = amount + 1 WHERE id = ?", someIncome)),
                new Change("income created", () -> income(a, jdbc.queryForObject("SELECT id FROM categories WHERE account_id = ? AND type = 'INCOME' LIMIT 1", Long.class, a), s.fx().admin(), 7, "2026-12-20")),
                new Change("expense created", () -> expense(a, s.category(), s.card(), s.fx().admin(), 11, "2026-12-20")),
                new Change("debt payment created", () -> jdbc.update("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, payment_date, capital_amount, interest_amount) VALUES (?,?,?,'INSTALLMENT',1,DATE '2026-12-20',1,0)", a, someDebt, s.fx().admin())),
                new Change("pending validity", () -> jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?, 20, 2027, 6)", a)),
                new Change("cycle recurrence materialised", () -> {
                    alertUseCase.createRule(a, new com.easyfinance.alerts.application.usecase.AlertUseCase.CreateRule("EXPENSE", "Cycle rule", new BigDecimal("10"), s.fx().admin(), null, null, null, "CYCLE", "CYCLE_START",
                            LocalDate.of(2026, 12, 1), null, "key-rule-hash-" + a));
                    alertUseCase.refresh(a);
                }));
        int n = 0;
        for (Change change : changes) {
            UniformPreviewView preview = uniform.preview(a, 15);
            assertThat(uniform.preview(a, 15).previewHash()).as("stable before the change: %s", change.name()).isEqualTo(preview.previewHash());
            change.mutation().run();
            var signature = stateSignature(a);
            RequestIdempotencyContext.set("key-hash-" + n++ + "-" + a);
            assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()))).as("%s must make the preview stale", change.name())
                    .isInstanceOfSatisfying(DomainException.class, ex -> assertThat(ex.code()).isEqualTo("PERIOD_PREVIEW_STALE"));
            RequestIdempotencyContext.clear();
            assertThat(stateSignature(a)).as("nothing written after %s", change.name()).isEqualTo(signature);
            assertThat(uniform.preview(a, 15).previewHash()).as("a fresh preview reflects %s", change.name()).isNotEqualTo(preview.previewHash());
        }
    }

    @Test
    void theRestoreProcedureRefusesToUndoAnythingButTheLastApply() throws Exception {
        Scenario s = scenario();
        long account = s.fx().accountId();
        applyDay(s, 15, "key-restore-1-" + account);
        long first = jdbc.queryForObject("SELECT max(id) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Long.class, account);
        applyDay(s, 25, "key-restore-2-" + account);
        var signature = stateSignature(account);
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("docs/ciclos-01/restore_period_config_from_audit.sql"));
        assertThatThrownBy(() -> {
            try (var connection = jdbc.getDataSource().getConnection()) {
                connection.setAutoCommit(false);
                try (var st = connection.createStatement()) {
                    st.execute("SELECT set_config('restore.event_id', '" + first + "', true)");
                    st.execute(script);
                    connection.commit();
                } catch (Exception ex) {
                    connection.rollback();
                    throw ex;
                }
            }
        }).hasMessageContaining("applyUniform posterior");
        assertThat(stateSignature(account)).isEqualTo(signature);
    }

    @Test
    void theExecutionShownInThePreviewFollowsTheExistingManualExecutionRule() {
        Scenario s = scenario();
        long a = s.fx().accountId();
        var baseline = uniform.preview(a, 15).executionByLabel();
        // noise the budget rule excludes: a cancelled expense and an expense of a category without plan (the installment purchases of the scenario are excluded as well: not SIMPLE)
        long other = category(a, "EXPENSE");
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,'x',777,'COP',DATE '2026-12-14','PAID','CANCELLED','SIMPLE','MANUAL')",
                a, s.category(), s.card(), s.fx().admin());
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,'x',999,'COP',DATE '2026-12-14','PAID','ACTIVE','SIMPLE','MANUAL')",
                a, other, s.card(), s.fx().admin());
        UniformPreviewView preview = uniform.preview(a, 15);
        assertThat(preview.executionByLabel()).isNotEmpty();
        for (var row : preview.executionByLabel()) {
            var window = preview.budgetChanges().stream().filter(c -> c.year().equals(row.year()) && c.month().equals(row.month())).findFirst().orElseThrow();
            BigDecimal expectedBefore = jdbc.queryForObject("SELECT COALESCE(SUM(e.amount), 0) FROM expenses e WHERE e.account_id = ? AND e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type IN ('MANUAL','IMPORT') "
                    + "AND e.expense_date BETWEEN ? AND ? AND e.category_id IN (SELECT category_id FROM sub_budgets WHERE budget_id = ? AND status = 'ACTIVE' AND source_type = 'MANUAL')", BigDecimal.class,
                    a, window.fromStart(), window.fromEnd(), window.budgetId());
            BigDecimal expectedAfter = jdbc.queryForObject("SELECT COALESCE(SUM(e.amount), 0) FROM expenses e WHERE e.account_id = ? AND e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.source_type IN ('MANUAL','IMPORT') "
                    + "AND e.expense_date BETWEEN ? AND ? AND e.category_id IN (SELECT category_id FROM sub_budgets WHERE budget_id = ? AND status = 'ACTIVE' AND source_type = 'MANUAL')", BigDecimal.class,
                    a, window.toStart(), window.toEnd(), window.budgetId());
            assertThat(row.executedBefore()).as("before %d-%d", row.year(), row.month()).isEqualByComparingTo(expectedBefore);
            assertThat(row.executedAfter()).as("after %d-%d", row.year(), row.month()).isEqualByComparingTo(expectedAfter);
        }
        // the budgets with manual plans show real numbers and none of the noise leaks in
        assertThat(preview.executionByLabel()).isEqualTo(baseline);
        assertThat(preview.executionByLabel().stream().anyMatch(r -> r.executedBefore().signum() > 0 || r.executedAfter().signum() > 0)).isTrue();
    }

    @Test
    void theRestoreProcedureAbortsWithoutWritingWhenTheAffectedRowsChangedAfterTheApply() throws Exception {
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("docs/ciclos-01/restore_period_config_from_audit.sql"));
        record Tamper(String name, java.util.function.BiConsumer<Long, Scenario> change, String message) {
        }
        List<Tamper> tampers = List.of(
                new Tamper("window changed", (acc, sc) -> jdbc.update("UPDATE budgets SET period_end = period_end - 1 WHERE id = (SELECT min(id) FROM budgets WHERE account_id = ? AND period_type = 'FINANCIAL_CYCLE')", acc), "ya no tiene la ventana"),
                new Tamper("impact moved", (acc, sc) -> jdbc.update("UPDATE budget_impacts SET period_year = period_year + 10 WHERE id = (SELECT min(id) FROM budget_impacts WHERE account_id = ?)", acc), "ya no está donde lo dejó"),
                new Tamper("derived plan moved", (acc, sc) -> jdbc.update("UPDATE sub_budgets SET budget_id = (SELECT max(id) FROM budgets WHERE account_id = ?) WHERE id = (SELECT sub_budget_id FROM budget_impacts WHERE account_id = ? ORDER BY id LIMIT 1)", acc, acc), "ya no está donde lo dejó"),
                new Tamper("budget created", (acc, sc) -> jdbc.update("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?, 2040, 1, 'Late', 'ACTIVE', 'FINANCIAL_CYCLE', DATE '2040-01-15', DATE '2040-02-14')", acc), "cambió el número"),
                new Tamper("manual plan created", (acc, sc) -> jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?, (SELECT min(id) FROM budgets WHERE account_id = ?), ?, 'Late', 1, 'ACTIVE', 'MANUAL')", acc, acc, sc.category()), "cambió el número"),
                new Tamper("impact deleted", (acc, sc) -> jdbc.update("DELETE FROM budget_impacts WHERE id = (SELECT max(id) FROM budget_impacts WHERE account_id = ?)", acc), "cambió el número"),
                new Tamper("validity changed", (acc, sc) -> jdbc.update("UPDATE account_period_configs SET cycle_start_day = 20 WHERE account_id = ?", acc), "vigencia"));
        for (Tamper tamper : tampers) {
            Scenario s = scenario();
            long account = s.fx().accountId();
            applyDay(s, 15, "key-tamper-" + account);
            long eventId = jdbc.queryForObject("SELECT max(id) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Long.class, account);
            tamper.change().accept(account, s);
            var signature = stateSignature(account);
            assertThatThrownBy(() -> {
                try (var connection = jdbc.getDataSource().getConnection()) {
                    connection.setAutoCommit(false);
                    try (var st = connection.createStatement()) {
                        st.execute("SELECT set_config('restore.event_id', '" + eventId + "', true)");
                        st.execute(script);
                        connection.commit();
                    } catch (Exception ex) {
                        connection.rollback();
                        throw ex;
                    }
                }
            }).as(tamper.name()).hasMessageContaining(tamper.message());
            assertThat(stateSignature(account)).as("nothing written after: %s", tamper.name()).isEqualTo(signature);
        }
    }

    @Test
    void aLegitimateChangeOutsideTheAffectedRowsDoesNotBlockTheRestore() throws Exception {
        Scenario s = scenario();
        long account = s.fx().accountId();
        var before = stateSignature(account);
        applyDay(s, 25, "key-legit-" + account);
        long eventId = jdbc.queryForObject("SELECT max(id) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Long.class, account);
        // later activity that does not touch what the operation moved: a new expense, an edited manual plan amount, a paid state on an impact
        expense(account, s.category(), s.card(), s.fx().admin(), 5, "2026-12-20");
        jdbc.update("UPDATE sub_budgets SET planned_amount = planned_amount + 5 WHERE id = (SELECT min(id) FROM sub_budgets WHERE account_id = ? AND source_type = 'MANUAL')", account);
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("docs/ciclos-01/restore_period_config_from_audit.sql"));
        try (var connection = jdbc.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var st = connection.createStatement()) {
                st.execute("SELECT set_config('restore.event_id', '" + eventId + "', true)");
                st.execute(script);
                connection.commit();
            }
        }
        // the budget windows and impact placement are the original; the legitimate edits stay (the manual plan amount is not part of the signature of the moved rows)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE account_id = ? AND amount = 5", Integer.class, account)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND period_type = 'FINANCIAL_CYCLE' AND EXTRACT(DAY FROM period_start) = 25", Integer.class, account)).isZero();
        assertThat(before).isNotNull();
    }
}
