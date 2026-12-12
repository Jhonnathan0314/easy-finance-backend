package com.easyfinance.liquidity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-09: loans received in cash and debt payments with a payment method: validation, idempotency, concurrency and atomicity, with real JWT. */
class FinancialFlowsDebtIT extends LiquidityITSupport {

    private long interestOnly(long a, long p, String name) {
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL',?,100,100,100,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, p, name, d("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',100,NULL,'UNKNOWN','NONE','ACTIVE')", a, debt);
        return debt;
    }

    private String loan(String amount, String date, Long method, Long participant, String key) {
        return "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":" + amount + ",\"movementDate\":\"" + date + "\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"CASH_INFLOW\""
                + (method == null ? "" : ",\"paymentMethodId\":" + method) + (participant == null ? "" : ",\"participantId\":" + participant) + ",\"idempotencyKey\":\"" + key + "\"}";
    }

    @Test
    void loanReceivedValidatesIsIdempotentAndMovesTheBalanceOnce() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        long debt = interestOnly(a, p1, "Prestamo");
        String url = api(a) + "/debts/" + debt + "/capital-movements";
        int audits = auditTotal(a);
        // every failure is atomic: nothing written, nothing audited
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-17", null, null, "key-notready-1")).code()).isEqualTo("CAPITAL_MOVEMENT_CASH_NOT_READY");
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-10", e.legacy().pmDebit(), p1, "key-beforeopen-1")).code()).isEqualTo("CAPITAL_MOVEMENT_CASH_BEFORE_OPENING");
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-17", e.legacy().pmCredit(), p1, "key-creditcard-1")).code()).isEqualTo("CAPITAL_MOVEMENT_PAYMENT_METHOD_INVALID");
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-25", e.legacy().pmDebit(), p1, "key-future-0001")).code()).isEqualTo("CAPITAL_MOVEMENT_DATE_IN_FUTURE");
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-17", e.legacy().pmDebit(), 99_999_999L, "key-participant-1")).code()).isEqualTo("CAPITAL_MOVEMENT_PARTICIPANT_INVALID");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Integer.class, debt)).isEqualTo(1);
        assertThat(auditTotal(a)).isEqualTo(audits);

        var before = balanceOf(fx.admin(), a, e.bank(), null);
        Reply created = httpPost(fx.admin(), url, loan("500", "2026-12-17", e.legacy().pmDebit(), p1, "key-loan-0001"));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.add(bd("500")));
        // replay: same content -> 200 and the same movement, nothing else is written
        Reply replay = httpPost(fx.admin(), url, loan("500", "2026-12-17", e.legacy().pmDebit(), p1, "key-loan-0001"));
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("movement").get("id").asLong()).isEqualTo(created.body().get("movement").get("id").asLong());
        // same key, different content (also a different method) -> conflict
        assertThat(httpPost(fx.admin(), url, loan("600", "2026-12-17", e.legacy().pmDebit(), p1, "key-loan-0001")).status()).isEqualTo(409);
        assertThat(httpPost(fx.admin(), url, loan("500", "2026-12-17", e.legacy().pmCash(), p1, "key-loan-0001")).status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Integer.class, debt)).isEqualTo(2);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.add(bd("500")));
        // the movement shows in the ledger with its own source type
        Reply ledger = httpGet(fx.admin(), api(a) + "/financial-accounts/" + e.bank() + "/movements?size=200");
        assertThat(ledger.body().get("content").toString()).contains("LOAN_DISBURSEMENT");
        // a member cannot register it for the other participant's... (writers are active members: a non member is rejected)
        assertThat(httpPost(fx.outsider(), url, loan("1", "2026-12-17", e.legacy().pmDebit(), p1, "key-outsider-1")).status()).isIn(403, 404);
    }

    @Test
    void concurrentSubmissionsOfTheSameLoanWriteOneMovement() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        long debt = interestOnly(a, p1, "Concurrente");
        String url = api(a) + "/debts/" + debt + "/capital-movements";
        var before = balanceOf(fx.admin(), a, e.bank(), null);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Reply>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<Reply> task = () -> {
                go.await();
                return httpPost(fx.admin(), url, loan("700", "2026-12-18", e.legacy().pmDebit(), p1, "key-concurrent-1"));
            };
            futures.add(pool.submit(task));
        }
        go.countDown();
        int created = 0;
        for (Future<Reply> f : futures) {
            Reply r = f.get();
            assertThat(r.status()).as(r.body().toString()).isIn(200, 201);
            if (r.status() == 201) {
                created++;
            }
        }
        pool.shutdown();
        assertThat(created).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ? AND cash_effect = 'CASH_INFLOW'", Integer.class, debt)).isEqualTo(1);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.add(bd("700")));
    }

    @Test
    void debtPaymentWithAMethodEntersTheBalanceAndWithheldOnesRejectIt() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        long debt = debt(a, p1, "MANUAL", null, "Deuda manual", 1_000_000, "ACTIVE");
        String url = api(a) + "/debts/" + debt + "/payments";
        var before = balanceOf(fx.admin(), a, e.bank(), null);
        String body = "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":100000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\",\"createExpense\":false,\"paymentMethodId\":" + e.legacy().pmDebit() + "}";
        Reply ok = httpPost(fx.admin(), url, body);
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT payment_method_id FROM debt_payments WHERE debt_id = ?", Long.class, debt)).isEqualTo(e.legacy().pmDebit());
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.subtract(bd("100000")));
        // a withheld payment never moves money: a method is rejected and nothing is written
        int payments = jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE debt_id = ?", Integer.class, debt);
        Reply withheld = httpPost(fx.admin(), url, "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":50000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\",\"cashflowTreatment\":\"ALREADY_WITHHELD\",\"paymentMethodId\":" + e.legacy().pmDebit() + "}");
        assertThat(withheld.code()).isEqualTo("DEBT_PAYMENT_METHOD_NOT_ALLOWED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE debt_id = ?", Integer.class, debt)).isEqualTo(payments);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.subtract(bd("100000")));
        // without a method the legacy behavior holds (the payment stays unassigned, never imputed)
        Reply legacy = httpPost(fx.admin(), url, "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":10000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\"}");
        assertThat(legacy.status()).isEqualTo(201);
        assertThat(balanceOf(fx.admin(), a, e.bank(), null)).isEqualByComparingTo(before.subtract(bd("100000")));
    }
}
