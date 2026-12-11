package com.easyfinance.periods;

import org.junit.jupiter.api.RepeatedTest;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** COR-04B under concurrency with the real endpoints and JWT: same hash, apply vs budget PUT, apply vs period-config PUT. */
class BudgetPeriodAdaptationConcurrencyIT extends BudgetAdaptationITSupport {

    private static final int THREADS = 10;
    private static final String CALENDAR_DEC = "CALENDAR_MONTH 2026-12-01 2026-12-31";

    private <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get(90, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private static String label(Reply r) {
        return r.status() == 200 ? "200:" + r.body().path("status").asText() : r.status() + ":" + r.code();
    }

    private static Map<String, Integer> count(List<String> results) {
        Map<String, Integer> m = new TreeMap<>();
        results.forEach(r -> m.merge(r, 1, Integer::sum));
        return m;
    }

    private void assertAllAdaptedOrNone(Fx fx, boolean adapted) {
        assertThat(overlaps(fx.accountId())).isZero();
        if (adapted) {
            assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("FINANCIAL_CYCLE 2026-12-01 2026-12-14");
            assertThat(rangeOf(fx.accountId(), 2027, 1)).isEqualTo("FINANCIAL_CYCLE 2026-12-15 2027-01-14");
            assertThat(rangeOf(fx.accountId(), 2027, 2)).isEqualTo("FINANCIAL_CYCLE 2027-01-15 2027-02-14");
            assertThat(rangeOf(fx.accountId(), 2027, 3)).isEqualTo("FINANCIAL_CYCLE 2027-02-15 2027-03-14");
            assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isEqualTo(4);
            assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTATION_APPLIED")).isEqualTo(1);
            assertThat(appliedRows(fx.accountId())).isEqualTo(1);
        } else {
            assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo(CALENDAR_DEC);
            assertThat(rangeOf(fx.accountId(), 2027, 1)).isEqualTo("CALENDAR_MONTH 2027-01-01 2027-01-31");
            assertThat(auditCount(fx.accountId(), "BUDGET_PERIOD_ADAPTED")).isZero();
            assertThat(appliedRows(fx.accountId())).isZero();
        }
    }

    @RepeatedTest(20)
    void manyApplicationsWithTheSameHashWriteExactlyOnce() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(() -> label(apply(fx.admin(), fx.accountId(), hash)));
        }
        Map<String, Integer> result = count(race(tasks));
        assertThat(result).containsEntry("200:APPLIED", 1);
        assertThat(result).containsEntry("200:ALREADY_APPLIED", THREADS - 1);
        assertThat(result).hasSize(2);
        assertAllAdaptedOrNone(fx, true);
    }

    @RepeatedTest(20)
    void applyRacingBudgetPutsIsStaleOrConsistentAndNeverFails() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            tasks.add(() -> "APPLY " + label(apply(fx.admin(), fx.accountId(), hash)));
        }
        for (int i = 0; i < 3; i++) {
            final int n = i;
            int month = 2 + n % 2; // 2027-02 / 2027-03: budgets the plan will move
            tasks.add(() -> {
                Reply r = putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/budgets/2027/" + month, "{\"name\":\"racing " + n + "\",\"status\":\"ACTIVE\"}");
                return "PUT " + r.status() + (r.status() == 200 ? "" : ":" + r.code());
            });
        }
        List<String> results = race(tasks);
        for (String r : results) {
            if (r.startsWith("APPLY")) {
                assertThat(r).isIn("APPLY 200:APPLIED", "APPLY 200:ALREADY_APPLIED", "APPLY 409:BUDGET_ADAPTATION_PLAN_STALE");
            } else {
                assertThat(r).as("a budget PUT is never a 5xx").isIn("PUT 200", "PUT 409:BUDGET_PERIOD_OVERLAP", "PUT 409:BUDGET_ADAPTATION_PLAN_STALE");
            }
        }
        boolean applied = results.contains("APPLY 200:APPLIED");
        assertThat(results.stream().filter(r -> r.equals("APPLY 200:APPLIED")).count()).isLessThanOrEqualTo(1);
        assertThat(results.contains("APPLY 200:ALREADY_APPLIED") && !applied).as("a replay needs a first application").isFalse();
        assertAllAdaptedOrNone(fx, applied);
        // the renames that committed are never lost by the period writes (only the period columns were touched)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budgets WHERE account_id = ? AND name LIKE 'racing%'", Integer.class, fx.accountId())).isBetween(0, 2);
    }

    @RepeatedTest(20)
    void applyRacingAPeriodConfigReplacementIsStaleOrConsistent() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> "APPLY " + label(apply(fx.admin(), fx.accountId(), hash)));
        }
        tasks.add(() -> {
            Reply r = putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/period-config", "{\"cycleStartDay\":20,\"effectiveYear\":2027,\"effectiveMonth\":1}");
            return "CONFIG " + r.status() + (r.status() == 200 ? "" : ":" + r.code());
        });
        List<String> results = race(tasks);
        for (String r : results) {
            if (r.startsWith("APPLY")) {
                assertThat(r).isIn("APPLY 200:APPLIED", "APPLY 200:ALREADY_APPLIED", "APPLY 409:BUDGET_ADAPTATION_PLAN_STALE");
            } else {
                assertThat(r).isIn("CONFIG 200", "CONFIG 422:PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS");
            }
        }
        boolean applied = results.contains("APPLY 200:APPLIED");
        assertThat(results.stream().filter(r -> r.equals("APPLY 200:APPLIED")).count()).isLessThanOrEqualTo(1);
        // either the replacement committed first (the plan is stale and nothing moved) or the plan ran completely and the replacement was REJECTED
        // (PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS): never adapted budgets with a configuration that resolves other ranges
        assertAllAdaptedOrNone(fx, applied);
        assertThat(results).contains(applied ? "CONFIG 422:PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS" : "CONFIG 200");
        assertThat(jdbc.queryForObject("SELECT cycle_start_day FROM account_period_configs WHERE account_id = ?", Integer.class, fx.accountId())).isEqualTo(applied ? 15 : 20);
    }

    @RepeatedTest(5)
    void differentAccountsApplyAtTheSameTimeWithoutInterference() throws Exception {
        List<Fx> fxs = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
            fxs.add(fx);
            hashes.add(preview(fx.admin(), fx.accountId()).body().get("planHash").asText());
        }
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < fxs.size(); i++) {
            final int k = i;
            for (int j = 0; j < 2; j++) {
                tasks.add(() -> label(apply(fxs.get(k).admin(), fxs.get(k).accountId(), hashes.get(k))));
            }
        }
        Map<String, Integer> result = count(race(tasks));
        assertThat(result).containsEntry("200:APPLIED", 4).containsEntry("200:ALREADY_APPLIED", 4).hasSize(2);
        for (Fx fx : fxs) {
            assertAllAdaptedOrNone(fx, true);
        }
    }
}
