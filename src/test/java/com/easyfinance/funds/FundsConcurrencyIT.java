package com.easyfinance.funds;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-10 under real concurrency (several threads, real transactions): the fund balance never goes negative with simultaneous withdrawals / cancellations / replacements, accumulated expense and transfer
 * references never exceed their record, idempotency holds with N identical requests and an expense edit races correctly with a utilization.
 */
class FundsConcurrencyIT extends FundsITSupport {

    private <T> List<T> parallel(int n, java.util.function.IntFunction<Callable<T>> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Callable<T> c = task.apply(i);
            futures.add(pool.submit(() -> {
                go.await();
                return c.call();
            }));
        }
        go.countDown();
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) {
            out.add(f.get());
        }
        pool.shutdown();
        return out;
    }

    private static long count(List<Reply> replies, int status) {
        return replies.stream().filter(r -> r.status() == status).count();
    }

    @Test
    void simultaneousWithdrawalsOnlyFitWhileTheBalanceStaysNonNegative() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Retiros", "CONTINGENCY", "FAMILY", null);
        ok(mv(fx.admin(), a, f, "OPENING_BALANCE", "1000", "2026-12-01", null));
        List<Reply> replies = parallel(8, i -> () -> mv(fx.admin(), a, f, i % 2 == 0 ? "WITHDRAWAL" : "UTILIZATION", "300", "2026-12-10", null));
        assertThat(count(replies, 201)).isEqualTo(3);
        assertThat(replies.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("FUND_BALANCE_INSUFFICIENT");
        assertThat(dbBalance(f)).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE fund_id = ? AND status = 'ACTIVE' AND movement_type <> 'OPENING_BALANCE'", Long.class, f)).isEqualTo(3L);
    }

    @Test
    void simultaneousCancellationsOfContributionsNeverLeaveANegativeBalance() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Anulaciones", "CONTINGENCY", "FAMILY", null);
        long c1 = ok(mv(fx.admin(), a, f, "CONTRIBUTION", "500", "2026-12-01", null));
        long c2 = ok(mv(fx.admin(), a, f, "CONTRIBUTION", "500", "2026-12-02", null));
        long c3 = ok(mv(fx.admin(), a, f, "CONTRIBUTION", "500", "2026-12-03", null));
        ok(mv(fx.admin(), a, f, "WITHDRAWAL", "1000", "2026-12-10", null));            // balance 500; each contribution alone could go (1000 left) but not two
        long[] ids = {c1, c2, c3};
        List<Reply> replies = parallel(3, i -> () -> cancel(fx.admin(), a, f, ids[i], "carrera"));
        assertThat(count(replies, 200)).isEqualTo(1);
        assertThat(replies.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("FUND_BALANCE_INSUFFICIENT");
        assertThat(dbBalance(f)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE fund_id = ? AND status = 'CANCELLED'", Long.class, f)).isEqualTo(1L);
    }

    @Test
    void aReplacementAndAWithdrawalRaceKeepsTheBalanceNonNegative() throws Exception {
        for (int round = 0; round < 3; round++) {
            Fx fx = fixture();
            long a = fx.accountId();
            long f = fund(fx.admin(), a, "Reemplazo", "CONTINGENCY", "FAMILY", null);
            long opening = ok(mv(fx.admin(), a, f, "OPENING_BALANCE", "1000", "2026-12-01", null));
            // replacing 1000 by 300 and withdrawing 400 cannot both happen: exactly one wins, whatever the order
            List<Reply> replies = parallel(2, i -> i == 0
                    ? () -> replace(fx.admin(), a, f, opening, "OPENING_BALANCE", "300", "2026-12-01", null)
                    : () -> mv(fx.admin(), a, f, "WITHDRAWAL", "400", "2026-12-10", null));
            assertThat(count(replies, 201)).as(replies.toString()).isEqualTo(1);
            assertThat(replies.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("FUND_BALANCE_INSUFFICIENT");
            assertThat(dbBalance(f).signum()).isGreaterThanOrEqualTo(0);
            assertThat(jdbc.queryForList("SELECT movement_date FROM fund_movements WHERE fund_id = ? AND status = 'ACTIVE'", f)).isNotEmpty();
        }
    }

    @Test
    void accumulatedExpenseAndTransferReferencesNeverExceedTheirRecordUnderConcurrency() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long transfer = transferOk(admin, a, e.bank(), e.cash(), "100000", "2026-12-19").body().get("id").asLong();
        long[] expenseFunds = new long[6];
        long[] heldFunds = new long[6];
        for (int i = 0; i < 6; i++) {
            expenseFunds[i] = fund(admin, a, "E" + i, "CONTINGENCY", "FAMILY", null);
            ok(mv(admin, a, expenseFunds[i], "OPENING_BALANCE", "500000", "2026-12-01", null));
            heldFunds[i] = fund(admin, a, "H" + i, "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        }
        List<Reply> uses = parallel(6, i -> () -> mv(admin, a, expenseFunds[i], "UTILIZATION", "30000", "2026-12-19", ",\"expenseId\":" + expense));
        assertThat(count(uses, 201)).isEqualTo(3);
        assertThat(uses.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("FUND_REFERENCE_EXCEEDS_RECORD");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM fund_movements WHERE expense_id = ? AND status = 'ACTIVE'", Long.class, expense)).isEqualTo(90_000L);
        List<Reply> contributions = parallel(6, i -> () -> mv(admin, a, heldFunds[i], "CONTRIBUTION", "30000", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + transfer));
        assertThat(count(contributions, 201)).isEqualTo(3);
        assertThat(contributions.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("FUND_REFERENCE_EXCEEDS_RECORD");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM fund_movements WHERE transfer_id = ? AND status = 'ACTIVE'", Long.class, transfer)).isEqualTo(90_000L);
    }

    @Test
    void anExpenseEditRacingAUtilizationLeavesAConsistentResult() throws Exception {
        for (int round = 0; round < 4; round++) {
            Fx fx = fixture();
            Ef08 e = setupEf08(fx);
            long a = fx.accountId();
            Actor admin = fx.admin();
            long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
            long f = fund(admin, a, "Carrera", "CONTINGENCY", "FAMILY", null);
            ok(mv(admin, a, f, "OPENING_BALANCE", "500000", "2026-12-01", null));
            String body = "{\"categoryId\":" + e.legacy().expCat() + ",\"paymentMethodId\":" + e.legacy().pmDebit() + ",\"description\":\"gasto\",\"amount\":30000,\"expenseDate\":\"2026-12-19\",\"paymentState\":\"PAID\"}";
            List<Reply> replies = parallel(2, i -> i == 0
                    ? () -> mv(admin, a, f, "UTILIZATION", "50000", "2026-12-19", ",\"expenseId\":" + expense)
                    : () -> httpPut(admin, api(a) + "/expenses/" + expense, body));
            // either the edit wins (expense 30.000, the utilization of 50.000 is then refused) or the utilization wins (the edit to 30.000 is refused with 409): never both
            long used = jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM fund_movements WHERE expense_id = ? AND status = 'ACTIVE'", Long.class, expense);
            java.math.BigDecimal amount = jdbc.queryForObject("SELECT amount FROM expenses WHERE id = ?", java.math.BigDecimal.class, expense);
            assertThat(amount.longValue()).as(replies.toString()).isGreaterThanOrEqualTo(used);
            assertThat(count(replies, 201) + count(replies, 200)).as(replies.toString()).isEqualTo(1);
            if (used > 0) {
                assertThat(replies.get(1).code()).isEqualTo("RECORD_REFERENCED_BY_FUND");
            } else {
                assertThat(replies.get(0).code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");
            }
        }
    }

    @Test
    void nIdenticalRequestsCreateExactlyOneFundAndOneMovement() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        String fundKey = key();
        String body = "{\"name\":\"Concurrente " + System.nanoTime() + "\",\"kind\":\"CONTINGENCY\",\"scope\":\"FAMILY\",\"idempotencyKey\":\"" + fundKey + "\"}";
        List<Reply> created = parallel(6, i -> () -> httpPost(fx.admin(), funds(a), body));
        assertThat(count(created, 201)).isEqualTo(1);
        assertThat(count(created, 200)).isEqualTo(5);
        assertThat(rows("funds", a)).isEqualTo(1);
        long f = created.stream().filter(r -> r.status() == 201).findFirst().orElseThrow().body().get("id").asLong();
        String mk = key();
        List<Reply> moves = parallel(6, i -> () -> mvKey(fx.admin(), a, f, "CONTRIBUTION", "100", "2026-12-10", mk, null));
        assertThat(count(moves, 201)).isEqualTo(1);
        assertThat(count(moves, 200)).isEqualTo(5);
        assertThat(rows("fund_movements", a)).isEqualTo(1);
        assertThat(auditCount(a, "FUND_MOVEMENT_CREATED")).isEqualTo(1);
        assertThat(dbBalance(f)).isEqualByComparingTo("100");
    }

    @Test
    void simultaneousContributionsAllFitAndTheBalanceIsTheirSum() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Aportes", "CONTINGENCY", "FAMILY", null);
        List<Reply> replies = parallel(8, i -> () -> mv(fx.admin(), a, f, "CONTRIBUTION", "100", "2026-12-10", null));
        assertThat(count(replies, 201)).isEqualTo(8);
        assertThat(dbBalance(f)).isEqualByComparingTo("800");
    }

    @Test
    void aTransferCancellationRacingAContributionLeavesAConsistentResult() throws Exception {
        for (int round = 0; round < 4; round++) {
            Fx fx = fixture();
            Ef08 e = setupEf08(fx);
            long a = fx.accountId();
            Actor admin = fx.admin();
            long f = fund(admin, a, "Transferencia", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
            long transfer = transferOk(admin, a, e.bank(), e.cash(), "100000", "2026-12-19").body().get("id").asLong();
            List<Reply> replies = parallel(2, i -> i == 0
                    ? () -> mv(admin, a, f, "CONTRIBUTION", "100000", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + transfer)
                    : () -> httpPost(admin, api(a) + "/transfers/" + transfer + "/cancel", "{\"reason\":\"carrera\"}"));
            String status = jdbc.queryForObject("SELECT status FROM account_transfers WHERE id = ?", String.class, transfer);
            long active = jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE transfer_id = ? AND status = 'ACTIVE'", Long.class, transfer);
            // never an ACTIVE contribution that references a cancelled transfer
            assertThat(status.equals("CANCELLED") && active > 0).as(replies.toString()).isFalse();
            if (active > 0) {
                assertThat(replies.get(1).code()).isEqualTo("TRANSFER_REFERENCED_BY_FUND");
            } else {
                assertThat(replies.get(0).code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
            }
        }
    }
}
