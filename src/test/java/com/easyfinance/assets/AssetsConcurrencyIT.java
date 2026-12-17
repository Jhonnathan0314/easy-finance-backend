package com.easyfinance.assets;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-12 under real concurrency: the accumulated reclassification of an expense / income never exceeds the record, an expense edit races correctly with a capitalization, one valuation per asset and date. */
class AssetsConcurrencyIT extends AssetsITSupport {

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
    void concurrentDebtAllocationsNeverExceedOneHundredPercent() throws Exception {
        Base b = base();
        Actor admin = b.fx().admin();
        long first = asset(admin, b.a(), "Activo A", "FAMILY", null);
        long second = asset(admin, b.a(), "Activo B", "FAMILY", null);
        long debt = debt(b.a(), admin.participantId(), "MANUAL", null, "Deuda compartida", 1_000_000, "ACTIVE");
        List<Reply> replies = parallel(2, i -> () -> httpPost(admin, assets(b.a()) + "/" + (i == 0 ? first : second) + "/debt-links",
                "{\"debtId\":" + debt + ",\"allocationPercent\":60,\"idempotencyKey\":\"" + key() + "\"}"));
        assertThat(count(replies, 201)).isEqualTo(1);
        assertThat(replies.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("ASSET_DEBT_ALLOCATION_EXCEEDS_100");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(allocation_percent),0) FROM asset_debt_links WHERE account_id = ? AND debt_id = ? AND status = 'ACTIVE'", java.math.BigDecimal.class, b.a(), debt))
                .isEqualByComparingTo("60");
    }

    @Test
    void twoCapitalizationsOfTheSameExpenseNeverExceedIt() throws Exception {
        for (int round = 0; round < 3; round++) {
            Base b = base();
            long a = b.a();
            long asset = asset(b.fx().admin(), a, "Obra", "FAMILY", null);
            long expense = exp(b, 1000, "2026-12-10");
            List<Reply> replies = parallel(6, i -> () -> capitalize(b.fx().admin(), a, asset, i % 2 == 0 ? "IMPROVEMENT" : "ACQUISITION", expense, "400"));
            assertThat(count(replies, 201)).as(replies.toString()).isEqualTo(2);                         // 2 x 400 fit in 1000, a third does not
            assertThat(replies.stream().filter(r -> r.status() == 422).map(Reply::code)).containsOnly("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED");
            assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM asset_capitalizations WHERE expense_id = ? AND status = 'ACTIVE'", java.math.BigDecimal.class, expense)).isEqualByComparingTo("800");
        }
    }

    @Test
    void twoDisposalsOfTheSameIncomeNeverExceedIt() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Lote", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-02-01", "100000");
        long income = inc(b, 1000, "2026-12-10");
        List<Reply> replies = parallel(6, i -> () -> dispose(admin, a, asset, "2026-12-1" + (1 + i), "10", "[" + income(income, "600") + "]"));
        assertThat(count(replies, 201)).as(replies.toString()).isEqualTo(1);
        assertThat(replies.stream().filter(r -> r.status() != 201).map(Reply::code)).isSubsetOf("CASH_REFERENCE_EXCEEDS_RECORD", "ASSET_HAS_ACTIVE_DISPOSAL", "DISPOSAL_DATE_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(di.amount), 0) FROM asset_disposal_incomes di JOIN asset_disposals d ON d.id = di.disposal_id WHERE di.income_id = ? AND d.status = 'ACTIVE'", java.math.BigDecimal.class, income))
                .isEqualByComparingTo("600");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_ownership_versions WHERE asset_id = ? AND origin = 'DISPOSAL' AND status = 'ACTIVE'", Long.class, asset)).isEqualTo(1L);
    }

    @Test
    void anExpenseEditAndACapitalizationRaceLeavesAConsistentRecord() throws Exception {
        for (int round = 0; round < 3; round++) {
            Base b = base();
            long a = b.a();
            Actor admin = b.fx().admin();
            long asset = asset(admin, a, "Mejora", "FAMILY", null);
            long expense = exp(b, 1000, "2026-12-10");
            String put = "{\"categoryId\":" + b.expCat() + ",\"paymentMethodId\":" + b.pm() + ",\"description\":\"editado\",\"amount\":700,\"expenseDate\":\"2026-12-10\",\"paymentState\":\"PAID\"}";
            List<Reply> replies = parallel(2, i -> i == 0 ? () -> capitalize(admin, a, asset, "IMPROVEMENT", expense, "800") : () -> httpPut(admin, api(a) + "/expenses/" + expense, put));
            // whatever the order: either the edit won (capitalizing 800 of 700 then fails) or the capitalization won (the edit is refused). Never both.
            java.math.BigDecimal amount = jdbc.queryForObject("SELECT amount FROM expenses WHERE id = ?", java.math.BigDecimal.class, expense);
            java.math.BigDecimal capitalized = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM asset_capitalizations WHERE expense_id = ? AND status = 'ACTIVE'", java.math.BigDecimal.class, expense);
            assertThat(capitalized.compareTo(amount)).as(replies.toString()).isLessThanOrEqualTo(0);
            assertThat(replies.get(0).status() == 201 && replies.get(1).status() == 200).as(replies.toString()).isFalse();
        }
    }

    @Test
    void twoValuationsOnTheSameDateOnlyOneWins() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Finca", "FAMILY", null);
        List<Reply> replies = parallel(6, i -> () -> valuation(admin, a, asset, "2026-12-05", "" + (1000 + i)));
        assertThat(count(replies, 201)).as(replies.toString()).isEqualTo(1);
        assertThat(replies.stream().filter(r -> r.status() != 201).map(Reply::code)).containsOnly("ASSET_VALUATION_DATE_DUPLICATED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_valuations WHERE asset_id = ? AND status = 'ACTIVE'", Long.class, asset)).isEqualTo(1L);
    }

    @Test
    void cancellingACapitalizationAndEditingItsExpenseNeverLeavesAReferenceOverTheRecord() throws Exception {
        Base b = base();
        long a = b.a();
        Actor admin = b.fx().admin();
        long asset = asset(admin, a, "Reforma", "FAMILY", null);
        long expense = exp(b, 1000, "2026-12-10");
        long cap = capitalizeOk(admin, a, asset, "IMPROVEMENT", expense, "900");
        String put = "{\"categoryId\":" + b.expCat() + ",\"paymentMethodId\":" + b.pm() + ",\"description\":\"editado\",\"amount\":800,\"expenseDate\":\"2026-12-10\",\"paymentState\":\"PAID\"}";
        List<Reply> replies = parallel(2, i -> i == 0 ? () -> cancelAt(admin, a, asset, "capitalizations", cap, "x") : () -> httpPut(admin, api(a) + "/expenses/" + expense, put));
        java.math.BigDecimal amount = jdbc.queryForObject("SELECT amount FROM expenses WHERE id = ?", java.math.BigDecimal.class, expense);
        java.math.BigDecimal capitalized = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM asset_capitalizations WHERE expense_id = ? AND status = 'ACTIVE'", java.math.BigDecimal.class, expense);
        assertThat(capitalized.compareTo(amount)).as(replies.toString()).isLessThanOrEqualTo(0);
        assertThat(replies.get(0).status()).isEqualTo(200);
    }
}
