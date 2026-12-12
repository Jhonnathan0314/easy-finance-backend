package com.easyfinance.liquidity;

import org.junit.jupiter.api.AfterEach;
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
 * EF-08 atomicity (a forced audit failure rolls the whole operation back), idempotency under N concurrent threads, concurrent transfers and opening balance vs transfer.
 * The forced failure is a DB trigger on audit_events scoped to one account and one event type, so no other test is affected.
 */
class LiquidityConcurrencyIT extends LiquidityITSupport {

    private final List<String> triggers = new ArrayList<>();

    @AfterEach
    void dropTriggers() {
        triggers.forEach(t -> jdbc.execute("DROP TRIGGER IF EXISTS " + t + " ON audit_events"));
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_ef08() CASCADE");
        triggers.clear();
    }

    private void failAuditOf(long accountId, String eventType) {
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_audit_ef08() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'forced audit failure'; END $$ LANGUAGE plpgsql");
        String name = "trg_fail_audit_" + accountId + "_" + eventType.toLowerCase();
        jdbc.execute("CREATE TRIGGER " + name + " BEFORE INSERT ON audit_events FOR EACH ROW WHEN (NEW.account_id = " + accountId + " AND NEW.event_type = '" + eventType + "') EXECUTE FUNCTION fail_audit_ef08()");
        triggers.add(name);
    }

    private <T> List<T> parallel(int n, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return task.call();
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

    private long count(String table, long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE account_id = ?", Long.class, accountId);
    }

    // ------------------------------------------------------------------------------------------------ atomicity

    @Test
    void aFailedAuditRollsBackTheWholeOperation() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        BigDecimalSnapshot snap = new BigDecimalSnapshot(balanceOf(fx.admin(), a, e.bank(), null), balanceOf(fx.admin(), a, e.cash(), null));

        long bank2 = financialAccount(fx.admin(), a, "Bank2 " + System.nanoTime(), "BANK_ACCOUNT", null);
        assertThat(opening(fx.admin(), a, bank2, "2026-12-14", "0").status()).isEqualTo(200);
        failAuditOf(a, "FINANCIAL_ACCOUNT_CREATED");
        long accounts = count("financial_accounts", a);
        assertThat(httpPost(fx.admin(), api(a) + "/financial-accounts", "{\"name\":\"Boom\",\"kind\":\"CASH\"}").status()).isEqualTo(500);
        assertThat(count("financial_accounts", a)).isEqualTo(accounts);

        failAuditOf(a, "ACCOUNT_TRANSFER_CREATED");
        long transfers = count("account_transfers", a);
        assertThat(transfer(fx.admin(), a, e.bank(), e.cash(), "1234", "2026-12-18").status()).isEqualTo(500);
        assertThat(count("account_transfers", a)).isEqualTo(transfers);

        failAuditOf(a, "ACCOUNT_TRANSFER_CANCELLED");
        long id = jdbc.queryForObject("SELECT MIN(id) FROM account_transfers WHERE account_id = ?", Long.class, a);
        assertThat(httpPost(fx.admin(), api(a) + "/transfers/" + id + "/cancel", "{\"reason\":\"will fail\"}").status()).isEqualTo(500);
        assertThat(jdbc.queryForObject("SELECT status FROM account_transfers WHERE id = ?", String.class, id)).isEqualTo("ACTIVE");

        failAuditOf(a, "OPENING_BALANCE_REPLACED");
        long openingBefore = jdbc.queryForObject("SELECT id FROM financial_account_opening_balances WHERE financial_account_id = ? AND status = 'ACTIVE'", Long.class, e.bank());
        assertThat(httpPut(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/opening-balance", "{\"balanceDate\":\"2026-12-14\",\"amount\":7,\"idempotencyKey\":\"rollback-open-1\"}").status()).isEqualTo(500);
        assertThat(jdbc.queryForObject("SELECT id FROM financial_account_opening_balances WHERE financial_account_id = ? AND status = 'ACTIVE'", Long.class, e.bank())).isEqualTo(openingBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_account_opening_balances WHERE idempotency_key = 'rollback-open-1'", Integer.class)).isZero();

        failAuditOf(a, "PAYMENT_METHOD_ACCOUNT_LINK_CHANGED");
        assertThat(link(fx.admin(), a, e.legacy().pmDebit(), bank2, "2026-12-19").status()).isEqualTo(500);
        assertThat(jdbc.queryForObject("SELECT effective_to IS NULL FROM payment_method_account_links WHERE payment_method_id = ? AND financial_account_id = ?", Boolean.class, e.legacy().pmDebit(), e.bank())).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_method_account_links WHERE financial_account_id = ?", Integer.class, bank2)).isZero();

        failAuditOf(a, "BALANCE_RECONCILIATION_CREATED");
        String base = api(a) + "/financial-accounts/" + e.bank() + "/reconciliations";
        Reply preview = httpPost(fx.admin(), base + "/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":5}");
        long recs = count("balance_reconciliations", a);
        assertThat(httpPost(fx.admin(), base, "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":5,\"idempotencyKey\":\"rollback-rec-1\",\"planHash\":\"" + preview.body().get("planHash").asText() + "\"}").status()).isEqualTo(500);
        assertThat(count("balance_reconciliations", a)).isEqualTo(recs);

        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(snap.bank);
        assertThat(balanceOf(fx.admin(), a, e.cash(), null)).isEqualByComparingTo(snap.cash);
    }

    private record BigDecimalSnapshot(java.math.BigDecimal bank, java.math.BigDecimal cash) {
    }

    // ------------------------------------------------------------------------------------------------ idempotency under concurrency

    @Test
    void sameIdempotencyKeyFromManyThreadsWritesOnce() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        int audits = auditCount(a, "ACCOUNT_TRANSFER_CREATED");
        long transfers = count("account_transfers", a);
        String body = "{\"fromFinancialAccountId\":" + e.bank() + ",\"toFinancialAccountId\":" + e.cash() + ",\"amount\":777,\"transferDate\":\"2026-12-19\",\"idempotencyKey\":\"same-key-transfer\"}";
        List<Reply> replies = parallel(8, () -> httpPost(fx.admin(), api(a) + "/transfers", body));
        assertThat(replies.stream().filter(r -> r.status() == 201).count()).isEqualTo(1);
        assertThat(replies.stream().filter(r -> r.status() == 200).count()).isEqualTo(7);
        assertThat(replies.stream().map(r -> r.body().get("id").asLong()).distinct().count()).isEqualTo(1);
        assertThat(count("account_transfers", a)).isEqualTo(transfers + 1);
        assertThat(auditCount(a, "ACCOUNT_TRANSFER_CREATED")).isEqualTo(audits + 1);

        // same key, other body, concurrently with the original: never a second write
        String other = body.replace("777", "778");
        List<Reply> mixed = parallel(6, () -> httpPost(fx.admin(), api(a) + "/transfers", other));
        assertThat(mixed).allMatch(r -> r.status() == 409 && r.code().equals("IDEMPOTENCY_KEY_REUSED"));

        // opening balance
        long acc = financialAccount(fx.admin(), a, "Idem " + System.nanoTime(), "BANK_ACCOUNT", null);
        String open = "{\"balanceDate\":\"2026-12-14\",\"amount\":100,\"idempotencyKey\":\"same-key-opening\"}";
        List<Reply> opens = parallel(8, () -> httpPut(fx.admin(), api(a) + "/financial-accounts/" + acc + "/opening-balance", open));
        assertThat(opens).allMatch(r -> r.status() == 200);
        assertThat(opens.stream().filter(r -> !r.body().get("replayed").asBoolean()).count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_account_opening_balances WHERE financial_account_id = ?", Integer.class, acc)).isEqualTo(1);
        assertThat(auditCount(a, "OPENING_BALANCE_SET")).isEqualTo(4 /* setup: bank, cash, card + this one */);

        // reconciliation
        Reply preview = httpPost(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/reconciliations/preview", "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1}");
        String rec = "{\"asOfDate\":\"2026-12-20\",\"declaredBalance\":1,\"idempotencyKey\":\"same-key-recon\",\"planHash\":\"" + preview.body().get("planHash").asText() + "\"}";
        List<Reply> recs = parallel(8, () -> httpPost(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/reconciliations", rec));
        assertThat(recs.stream().filter(r -> r.status() == 201).count()).isEqualTo(1);
        assertThat(recs.stream().filter(r -> r.status() == 200).count()).isEqualTo(7);
        assertThat(count("balance_reconciliations", a)).isEqualTo(1);
        assertThat(auditCount(a, "BALANCE_RECONCILIATION_CREATED")).isEqualTo(1);
    }

    @Test
    void concurrentDistinctTransfersAreAllAppliedExactlyOnce() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        var bankBefore = balanceOf(fx.admin(), a, e.bank(), null);
        var cashBefore = balanceOf(fx.admin(), a, e.cash(), null);
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        List<Reply> replies = parallel(10, () -> httpPost(fx.admin(), api(a) + "/transfers", "{\"fromFinancialAccountId\":" + e.bank() + ",\"toFinancialAccountId\":" + e.cash()
                + ",\"amount\":1000,\"transferDate\":\"2026-12-19\",\"idempotencyKey\":\"parallel-" + n.incrementAndGet() + "-" + System.nanoTime() + "\"}"));
        assertThat(replies).allMatch(r -> r.status() == 201);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(bankBefore.subtract(bd("10000")));
        assertThat(balanceOf(fx.admin(), a, e.cash(), null)).isEqualByComparingTo(cashBefore.add(bd("10000")));
        // concurrent opposite transfers (lock order by id: no deadlock)
        List<Reply> crossed = parallel(8, () -> {
            int i = n.incrementAndGet();
            boolean forward = i % 2 == 0;
            return httpPost(fx.admin(), api(a) + "/transfers", "{\"fromFinancialAccountId\":" + (forward ? e.bank() : e.cash()) + ",\"toFinancialAccountId\":" + (forward ? e.cash() : e.bank())
                    + ",\"amount\":10,\"transferDate\":\"2026-12-19\",\"idempotencyKey\":\"crossed-" + i + "-" + System.nanoTime() + "\"}");
        });
        assertThat(crossed).allMatch(r -> r.status() == 201);
    }

    @Test
    void openingBalanceVersusTransferNeverLeavesATransferBeforeTheOpening() throws Exception {
        for (int round = 0; round < 6; round++) {
            Fx fx = fixture();
            long a = fx.accountId();
            long p = fx.admin().participantId();
            long bank = financialAccount(fx.admin(), a, "Race bank " + System.nanoTime(), "BANK_ACCOUNT", p);
            long cash = financialAccount(fx.admin(), a, "Race cash " + System.nanoTime(), "CASH", p);
            assertThat(opening(fx.admin(), a, bank, "2026-12-14", "1000").status()).isEqualTo(200);
            assertThat(opening(fx.admin(), a, cash, "2026-12-14", "0").status()).isEqualTo(200);
            int r = round;
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<Reply> t = pool.submit(() -> {
                go.await();
                return transfer(fx.admin(), a, bank, cash, "10", "2026-12-16");
            });
            Future<Reply> o = pool.submit(() -> {
                go.await();
                return httpPut(fx.admin(), api(a) + "/financial-accounts/" + bank + "/opening-balance",
                        "{\"balanceDate\":\"2026-12-17\",\"amount\":500,\"idempotencyKey\":\"race-open-" + r + "-" + System.nanoTime() + "\"}");
            });
            go.countDown();
            Reply tr = t.get();
            Reply op = o.get();
            pool.shutdown();
            // exactly one winner per ordering: either the transfer was written and the opening refused, or the opening moved and the transfer was refused
            assertThat(tr.status() == 201 ^ op.status() == 200).as("transfer " + tr.status() + " " + tr.code() + " / opening " + op.status() + " " + op.code()).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_transfers t JOIN financial_account_opening_balances o ON o.account_id = t.account_id "
                    + "AND (o.financial_account_id = t.from_financial_account_id) AND o.status = 'ACTIVE' WHERE t.account_id = ? AND t.status = 'ACTIVE' AND t.transfer_date <= o.balance_date", Integer.class, a)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_account_opening_balances WHERE financial_account_id = ? AND status = 'ACTIVE'", Integer.class, bank)).isEqualTo(1);
        }
    }

    @Test
    void liquidityWritersCoexistWithTheBudgetAdaptationLockOrder() throws Exception {
        // writers take the account row FOR SHARE (as the COR-04B writers do): many of them never block each other, and the adaptation (FOR NO KEY UPDATE) excludes them
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        List<Reply> replies = parallel(6, () -> {
            String key = "coexist-" + System.nanoTime() + "-" + Thread.currentThread().getId();
            return httpPost(fx.admin(), api(a) + "/transfers", "{\"fromFinancialAccountId\":" + e.bank() + ",\"toFinancialAccountId\":" + e.cash() + ",\"amount\":5,\"transferDate\":\"2026-12-19\",\"idempotencyKey\":\"" + key + "\"}");
        });
        assertThat(replies).allMatch(r -> r.status() == 201);
        // a held account lock FOR NO KEY UPDATE (the adaptation) makes a writer wait, never deadlock: release it and the writer completes
        var tx = new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.query("SELECT id FROM accounts WHERE id = ? FOR NO KEY UPDATE", rs -> {
            }, a);
            locked.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }));
        locked.await();
        Future<Reply> writer = pool.submit(() -> transfer(fx.admin(), a, e.bank(), e.cash(), "9", "2026-12-19"));
        Thread.sleep(500);
        assertThat(writer.isDone()).as("the writer waits for the adaptation lock").isFalse();
        release.countDown();
        holder.get();
        assertThat(writer.get().status()).isEqualTo(201);
        pool.shutdown();
    }
}
