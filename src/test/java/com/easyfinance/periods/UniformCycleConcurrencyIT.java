package com.easyfinance.periods;

import com.easyfinance.expenses.application.command.CreateInstallmentExpenseCommand;
import com.easyfinance.expenses.application.port.in.CreateInstallmentExpensePort;
import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.periods.application.port.out.UniformCycleRepositoryPort;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.domain.DomainException;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CICLOS-01 F2 (I6): serialisation of applyUniform against the writers of the account, against itself, and consistency of concurrent readers.
 * The lock is held deterministically by pausing INSIDE the transaction (after the budgets were rewritten, before the validities are replaced).
 */
@Import(UniformCycleConcurrencyIT.Pause.class)
class UniformCycleConcurrencyIT extends PeriodsITSupport {

    @Autowired UniformCyclePort uniform;
    @Autowired CreateInstallmentExpensePort installments;
    @Autowired com.easyfinance.income.application.port.in.AssignIncomePeriodPort assignIncome;

    static volatile long pauseMillis;
    static final AtomicLong PAUSE_STARTED = new AtomicLong();
    static final AtomicBoolean PAUSED_ONCE = new AtomicBoolean();

    @TestConfiguration
    static class Pause {
        @Bean
        static BeanPostProcessor uniformRepositoryPause() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof UniformCycleRepositoryPort)) {
                        return bean;
                    }
                    return Proxy.newProxyInstance(bean.getClass().getClassLoader(), new Class<?>[]{UniformCycleRepositoryPort.class}, (proxy, method, args) -> {
                        if (method.getName().equals("replaceValidities") && pauseMillis > 0 && PAUSED_ONCE.compareAndSet(false, true)) {
                            PAUSE_STARTED.set(System.nanoTime());
                            Thread.sleep(pauseMillis); // still inside the transaction, holding the account lock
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
    void reset() {
        pauseMillis = 0;
        PAUSED_ONCE.set(false);
        RequestIdempotencyContext.clear();
    }

    private Fx account() {
        clock.today.set(LocalDate.of(2026, 12, 10));
        Fx fx = fixture();
        long category = category(fx.accountId(), "EXPENSE");
        long card = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), "Card" + System.nanoTime(), "card" + System.nanoTime(), "CREDIT_CARD", "ACTIVE");
        currentUser.as(fx.admin());
        installments.createInstallmentExpense(new CreateInstallmentExpenseCommand(fx.accountId(), null, category, card, "Base", Money.cop(new BigDecimal("600000")), LocalDate.parse("2026-10-01"), 6,
                Money.cop(new BigDecimal("100000")), LocalDate.parse("2026-10-20"), "Base", null));
        return fx;
    }

    private long categoryOf(long accountId) {
        return jdbc.queryForObject("SELECT id FROM categories WHERE account_id = ? AND type = 'EXPENSE' LIMIT 1", Long.class, accountId);
    }

    private long cardOf(long accountId) {
        return jdbc.queryForObject("SELECT id FROM payment_methods WHERE account_id = ? LIMIT 1", Long.class, accountId);
    }

    private <T> T within(Future<T> f) throws Exception {
        return f.get(60, TimeUnit.SECONDS);
    }

    private int violations(long accountId) {
        // one statement = one snapshot: impact in the budget of its label, derived plan in the same budget, installment date inside the budget window
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM budget_impacts i JOIN budgets b ON b.id = i.budget_id WHERE i.account_id = ? AND (b.year <> i.period_year OR b.month <> i.period_month))
                     + (SELECT COUNT(*) FROM budget_impacts i JOIN sub_budgets s ON s.id = i.sub_budget_id WHERE i.account_id = ? AND s.budget_id <> i.budget_id)
                     + (SELECT COUNT(*) FROM (SELECT d.start_date + ((row_number() OVER (PARTITION BY i.debt_id ORDER BY i.period_year, i.period_month)) - 1) * INTERVAL '1 month' AS due, b.period_start, b.period_end
                          FROM budget_impacts i JOIN debts d ON d.id = i.debt_id JOIN budgets b ON b.id = i.budget_id WHERE i.account_id = ?) q WHERE q.due < q.period_start OR q.due > q.period_end)
                """, Integer.class, accountId, accountId, accountId);
    }

    @Test
    void aWriterOfDebtsWaitsForApplyAndEndsWithTheNewWindowWithoutDeadlock() throws Exception {
        Fx fx = account();
        long a = fx.accountId();
        var preview = uniform.preview(a, 15);
        pauseMillis = 1500;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Long> apply = pool.submit(() -> {
                RequestIdempotencyContext.set("key-conc-apply-" + a);
                uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()));
                return System.nanoTime();
            });
            while (PAUSE_STARTED.get() == 0) {
                Thread.sleep(10);
            }
            Thread.sleep(200);
            long writerStarted = System.nanoTime();
            Future<Long> writer = pool.submit(() -> {
                installments.createInstallmentExpense(new CreateInstallmentExpenseCommand(a, null, categoryOf(a), cardOf(a), "Concurrent", Money.cop(new BigDecimal("300000")), LocalDate.parse("2026-12-01"), 3,
                        Money.cop(new BigDecimal("100000")), LocalDate.parse("2026-12-20"), "Concurrent", null));
                return System.nanoTime();
            });
            long applied = within(apply);
            long written = within(writer);
            assertThat(written).as("the writer must finish after apply released the account lock").isGreaterThan(applied - 50_000_000L);
            assertThat((written - writerStarted) / 1_000_000).as("it really waited").isGreaterThan(800);
            // the writer saw the NEW window: its installments (due 12-20, 01-20, 02-20) are in the cycles 12-15..01-14 -> label 2027-01, ...
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts i JOIN debts d ON d.id = i.debt_id WHERE i.account_id = ? AND d.name = 'Concurrent' AND i.period_year = 2027 AND i.period_month = 1", Integer.class, a)).isEqualTo(1);
            assertThat(violations(a)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoAppliesAreSerialisedAndTheLoserIsToldItsPreviewIsStale() throws Exception {
        Fx fx = account();
        long a = fx.accountId();
        var p15 = uniform.preview(a, 15);
        var p25 = uniform.preview(a, 25);
        pauseMillis = 800; // the first one to reach the pause holds the lock long enough for the other to queue behind it
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Callable<String> day15 = () -> run(go, a, 15, p15.previewHash(), "key-15-" + a);
            Callable<String> day25 = () -> run(go, a, 25, p25.previewHash(), "key-25-" + a);
            Future<String> f15 = pool.submit(day15);
            Future<String> f25 = pool.submit(day25);
            go.countDown();
            List<String> results = List.of(within(f15), within(f25));
            assertThat(results).containsExactlyInAnyOrder("OK", "PERIOD_PREVIEW_STALE");
            String winner = results.get(0).equals("OK") ? "15" : "25";
            assertThat(jdbc.queryForObject("SELECT cycle_start_day FROM account_period_configs WHERE account_id = ?", String.class, a)).isEqualTo(winner);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Integer.class, a)).isEqualTo(1);
            assertThat(violations(a)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theSameRequestSentTwiceAtOnceIsAppliedOnce() throws Exception {
        Fx fx = account();
        long a = fx.accountId();
        var preview = uniform.preview(a, 15);
        pauseMillis = 600;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<String> first = pool.submit(() -> run(go, a, 15, preview.previewHash(), "key-dup-" + a));
            Future<String> second = pool.submit(() -> run(go, a, 15, preview.previewHash(), "key-dup-" + a));
            go.countDown();
            assertThat(List.of(within(first), within(second))).containsOnly("OK");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = 'ACCOUNT_PERIOD_CONFIG_APPLIED'", Integer.class, a)).isEqualTo(1);
            assertThat(violations(a)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void readersNeverSeeAMixedStateWhileTheCycleChangesRepeatedly() throws Exception {
        Fx fx = account();
        long a = fx.accountId();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        AtomicBoolean running = new AtomicBoolean(true);
        List<Integer> seen = new ArrayList<>();
        try {
            List<Future<Integer>> readers = new ArrayList<>();
            for (int r = 0; r < 2; r++) {
                readers.add(pool.submit(() -> {
                    int worst = 0;
                    int reads = 0;
                    while (running.get()) {
                        worst = Math.max(worst, violations(a));
                        reads++;
                    }
                    seen.add(reads);
                    return worst;
                }));
            }
            Future<?> writer = pool.submit(() -> {
                int[] days = {15, 25, 1, 15, 1, 25, 15, 1, 25, 1, 15, 25};
                for (int i = 0; i < days.length; i++) {
                    RequestIdempotencyContext.set("key-read-" + a + "-" + i);
                    uniform.apply(new ApplyUniformCycle(a, days[i], uniform.preview(a, days[i]).previewHash()));
                    RequestIdempotencyContext.clear();
                }
                return null;
            });
            within(writer);
            running.set(false);
            for (Future<Integer> reader : readers) {
                assertThat(within(reader)).as("a reader saw an inconsistent snapshot").isZero();
            }
            assertThat(seen.stream().mapToInt(Integer::intValue).sum()).as("the readers really ran during the changes").isGreaterThan(50);
        } finally {
            running.set(false);
            pool.shutdownNow();
        }
    }

    @Test
    void anIncomeAssignmentMadeWhileApplyHoldsTheLockWaitsAndIsNeverLost() throws Exception {
        Fx fx = account();
        long a = fx.accountId();
        long incomeCategory = category(a, "INCOME");
        income(a, incomeCategory, fx.admin(), 1_000_000, "2026-12-12");
        long incomeId = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ?", Long.class, a);
        var preview = uniform.preview(a, 15);
        pauseMillis = 1200;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Long> apply = pool.submit(() -> {
                RequestIdempotencyContext.set("key-conc-income-" + a);
                uniform.apply(new ApplyUniformCycle(a, 15, preview.previewHash()));
                return System.nanoTime();
            });
            while (PAUSE_STARTED.get() == 0) {
                Thread.sleep(10);
            }
            Thread.sleep(200);
            long started = System.nanoTime();
            Future<Long> assign = pool.submit(() -> {
                assignIncome.assignPeriod(new com.easyfinance.income.application.command.AssignIncomePeriodCommand(a, incomeId, com.easyfinance.income.application.command.FinancialPeriodChoice.explicit(2026, 11)));
                return System.nanoTime();
            });
            long applied = within(apply);
            long assigned = within(assign);
            assertThat(assigned).as("the assignment waited for the account lock").isGreaterThan(applied - 50_000_000L);
            assertThat((assigned - started) / 1_000_000).isGreaterThan(700);
            assertThat(jdbc.queryForObject("SELECT assigned_period_year || '-' || assigned_period_month FROM incomes WHERE id = ?", String.class, incomeId)).isEqualTo("2026-11");
            assertThat(violations(a)).isZero();
            // and a preview taken BEFORE the assignment is now stale: the next apply needs a fresh one
            RequestIdempotencyContext.set("key-conc-income-2-" + a);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> uniform.apply(new ApplyUniformCycle(a, 25, uniform.preview(a, 15).previewHash()))).isInstanceOf(DomainException.class);
        } finally {
            pool.shutdownNow();
        }
    }

    private String run(CountDownLatch go, long account, int day, String hash, String key) throws Exception {
        go.await();
        RequestIdempotencyContext.set(key);
        try {
            uniform.apply(new ApplyUniformCycle(account, day, hash));
            return "OK";
        } catch (DomainException ex) {
            return ex.code();
        } finally {
            RequestIdempotencyContext.clear();
        }
    }
}
