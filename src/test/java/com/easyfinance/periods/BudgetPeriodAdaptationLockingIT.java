package com.easyfinance.periods;

import com.easyfinance.budgets.application.command.CreateDebtBudgetImpactsCommand;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.shared.domain.Money;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** COR-04B: impact / payment writers and the adaptation exclude each other through the account lock (shared vs exclusive), with a consistent lock order. */
class BudgetPeriodAdaptationLockingIT extends BudgetAdaptationITSupport {

    @Autowired DataSource dataSource;
    @Autowired BudgetDebtImpactPort impacts;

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

    @Test
    void anImpactWriterHoldingTheAccountLockMakesTheApplyWaitAndThenRevalidate() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        Map0 before = new Map0(periods(fx.accountId()).toString());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection writer = dataSource.getConnection()) {
            writer.setAutoCommit(false);
            try (PreparedStatement ps = writer.prepareStatement("SELECT id FROM accounts WHERE id = ? FOR SHARE")) { // what every impact/payment writer does first
                ps.setLong(1, fx.accountId());
                ps.executeQuery();
            }
            Future<Reply> apply = pool.submit(() -> apply(fx.admin(), fx.accountId(), hash));
            Thread.sleep(1500);
            assertThat(apply.isDone()).as("the apply must wait for the in-flight writer").isFalse();
            // the writer finishes: a debt payment dated 2026-12-20 (inside December's current range, outside its target) for a debt with a PAID impact
            try (PreparedStatement ps = writer.prepareStatement("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, payment_date, capital_amount, interest_amount) VALUES (?,?,?,'INSTALLMENT',1000,DATE '2026-12-20',1000,0)")) {
                ps.setLong(1, fx.accountId());
                ps.setLong(2, holder[0].debtPaidDec());
                ps.setLong(3, fx.admin().participantId());
                ps.executeUpdate();
            }
            writer.commit();
            Reply r = apply.get(30, TimeUnit.SECONDS);
            // the plan recomputed under the lock has the December item BLOCKED (it left the hash), so the confirmed hash is stale: nothing is written
            assertThat(r.status()).as(r.body().toString()).isEqualTo(409);
            assertThat(r.code()).isEqualTo("BUDGET_ADAPTATION_PLAN_STALE");
        } finally {
            pool.shutdownNow();
        }
        assertThat(periods(fx.accountId()).toString()).isEqualTo(before.value());
        assertThat(appliedRows(fx.accountId())).isZero();
        assertThat(item(preview(fx.admin(), fx.accountId()).body(), 2026, 12).get("blockers").get(0).get("code").asText()).isEqualTo("BUDGET_IMPACT_OUT_OF_RANGE");
    }

    private record Map0(String value) {
    }

    @Test
    void writersShareTheLockAmongThemselvesAndTheOtherAccountsAreFree() throws Exception {
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), null);
        try (Connection a = dataSource.getConnection(); Connection b = dataSource.getConnection()) {
            a.setAutoCommit(false);
            b.setAutoCommit(false);
            for (Connection c : List.of(a, b)) {
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM accounts WHERE id = ? FOR SHARE")) {
                    ps.setLong(1, fx.accountId());
                    ps.executeQuery();
                }
            }
            a.rollback();
            b.rollback();
        }
        assertThat(preview(fx.admin(), fx.accountId()).status()).isEqualTo(200); // the preview takes no lock
    }

    @RepeatedTest(20)
    void applyRacingAnInstallmentImpactCreationLeavesNoImpactInAnAdaptedWrongBudget() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        long debt = debt(fx.accountId(), fx.admin().participantId(), "racing installment");
        List<Callable<String>> tasks = new ArrayList<>();
        tasks.add(() -> {
            Reply r = apply(fx.admin(), fx.accountId(), hash);
            return "APPLY " + (r.status() == 200 ? "200:" + r.body().get("status").asText() : r.status() + ":" + r.code());
        });
        tasks.add(() -> {
            try {
                impacts.createImpactsForInstallmentDebt(new CreateDebtBudgetImpactsCommand(fx.accountId(), debt, null, holder[0].category(), fx.admin().participantId(), "racing",
                        Money.cop(java.math.BigDecimal.valueOf(100_000)), 1, Money.cop(java.math.BigDecimal.valueOf(100_000)), d("2027-02-20")));
                return "IMPACT ok";
            } catch (Exception ex) {
                return "IMPACT " + ex.getClass().getSimpleName() + ":" + ex.getMessage();
            }
        });
        List<String> results = race(tasks);
        assertThat(results).anyMatch(r -> r.equals("IMPACT ok"));
        assertThat(results.stream().filter(r -> r.startsWith("APPLY")).findFirst().orElseThrow())
                .isIn("APPLY 200:APPLIED", "APPLY 422:BUDGET_ADAPTATION_BLOCKED", "APPLY 409:BUDGET_ADAPTATION_PLAN_STALE");
        assertThat(overlaps(fx.accountId())).isZero();
        // the impact always lives in the budget that contains its date NOW (never in a budget that moved away from it)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts i JOIN budgets b ON b.id = i.budget_id WHERE i.account_id = ? AND i.debt_id = ? AND NOT (DATE '2027-02-20' BETWEEN b.period_start AND b.period_end)",
                Integer.class, fx.accountId(), debt)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM budget_impacts WHERE account_id = ? AND debt_id = ?", Integer.class, fx.accountId(), debt)).isEqualTo(1);
    }

    @RepeatedTest(20)
    void applyRacingADebtPaymentThroughTheRealEndpointIsBlockedOrConsistentWithoutServerErrors() throws Exception {
        Seed[] holder = new Seed[1];
        Fx fx = scenario(YearMonth.of(2026, 11), YearMonth.of(2027, 3), holder);
        String hash = preview(fx.admin(), fx.accountId()).body().get("planHash").asText();
        long debt = holder[0].debtPaidDec();
        List<Callable<String>> tasks = new ArrayList<>();
        tasks.add(() -> {
            Reply r = apply(fx.admin(), fx.accountId(), hash);
            return "APPLY " + (r.status() == 200 ? "200:" + r.body().get("status").asText() : r.status() + ":" + r.code());
        });
        tasks.add(() -> {
            var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/accounts/" + fx.accountId() + "/debts/" + debt + "/payments")
                    .header("Authorization", fx.admin().bearer()).contentType("application/json")
                    .content("{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":1000,\"paymentDate\":\"2026-12-20\",\"createExpense\":false}")).andReturn().getResponse();
            return "PAY " + response.getStatus() + (response.getStatus() >= 400 ? ":" + response.getContentAsString() : "");
        });
        List<String> results = race(tasks);
        String apply = results.stream().filter(r -> r.startsWith("APPLY")).findFirst().orElseThrow();
        String pay = results.stream().filter(r -> r.startsWith("PAY")).findFirst().orElseThrow();
        assertThat(apply).isIn("APPLY 200:APPLIED", "APPLY 422:BUDGET_ADAPTATION_BLOCKED", "APPLY 409:BUDGET_ADAPTATION_PLAN_STALE");
        assertThat(pay).as("the payment is never a 5xx").startsWith("PAY 20");
        assertThat(overlaps(fx.accountId())).isZero();
        int payments = jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE account_id = ? AND payment_date = DATE '2026-12-20'", Integer.class, fx.accountId());
        assertThat(payments).isEqualTo(1);
        if (apply.equals("APPLY 200:APPLIED")) {
            // the payment came after the adaptation (it then belongs to the new range of 2027-01); the opposite order must have blocked the apply
            assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("FINANCIAL_CYCLE 2026-12-01 2026-12-14");
        } else {
            assertThat(rangeOf(fx.accountId(), 2026, 12)).isEqualTo("CALENDAR_MONTH 2026-12-01 2026-12-31");
            assertThat(appliedRows(fx.accountId())).isZero();
        }
    }
}
