package com.easyfinance.cards;

import com.easyfinance.funds.FundsITSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-11 final adjustments: link protection, concurrent overlapping statements, eligible card payments across funds, end-to-end calendar (transition). */
class CardsFinalIT extends FundsITSupport {

    private static String base(long a, long card) {
        return api(a) + "/card-accounts/" + card;
    }

    private static String stmt(String start, String cut, String key) {
        return "{\"periodStart\":\"" + start + "\",\"cutDate\":\"" + cut + "\",\"statementTotal\":1000,\"idempotencyKey\":\"" + key + "\"}";
    }

    @Test
    void linkChangesThatWouldReassignCardHistoryAreRejected() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long other = financialAccount(fx.admin(), a, "Other card " + System.nanoTime(), "CREDIT_CARD", fx.admin().participantId());
        assertThat(opening(fx.admin(), a, other, "2026-12-14", "0").status()).isEqualTo(200);
        // installment debt of the card's method + a second card: re-linking would count the capital on both cards
        Reply relink = link(fx.admin(), a, e.legacy().pmCredit(), other, null);
        assertThat(relink.status()).as(relink.body().toString()).isEqualTo(409);
        assertThat(relink.code()).isEqualTo("PAYMENT_METHOD_LINK_REFERENCED_BY_CARD");
        assertThat(relink.body().toString()).contains("installmentDebts");
        // with a composition the removal is rejected too; without card data it works exactly as before (EF-08)
        assertThat(httpPut(fx.admin(), base(a, e.card()) + "/opening-composition", "{\"declaredTotal\":900000,\"idempotencyKey\":\"lnk-comp-0001\"}").status()).isEqualTo(200);
        Reply unlink = httpPut(fx.admin(), api(a) + "/payment-methods/" + e.legacy().pmCredit() + "/financial-account", "{\"financialAccountId\":null}");
        assertThat(unlink.code()).isEqualTo("PAYMENT_METHOD_LINK_REFERENCED_BY_CARD");
        // other methods (bank / cash) are untouched by the guard
        long wallet = method(a, "DIGITAL_WALLET");
        assertThat(link(fx.admin(), a, wallet, e.bank(), null).status()).isEqualTo(200);
        assertThat(link(fx.admin(), a, e.legacy().pmCash(), e.cash(), null).status()).isEqualTo(200);
        // nothing changed in the history of the credit method
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_method_account_links WHERE account_id = ? AND payment_method_id = ?", Integer.class, a, e.legacy().pmCredit())).isEqualTo(1);
    }

    @Test
    void concurrentOverlappingStatementsCannotCoexist() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Callable<Reply>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int n = i;
            tasks.add(() -> httpPost(fx.admin(), base(a, e.card()) + "/statements", stmt("2026-12-1" + (5 + n % 3), "2026-12-19", "race-stmt-" + System.nanoTime() + n)));
        }
        int created = 0;
        for (Future<Reply> f : pool.invokeAll(tasks)) {
            if (f.get().status() == 201) {
                created++;
            } else {
                assertThat(f.get().code()).isEqualTo("STATEMENT_PERIOD_OVERLAP");
            }
        }
        assertThat(created).isEqualTo(1);
        // replace vs register: the register of an overlapping period never survives
        long first = jdbc.queryForObject("SELECT id FROM card_statements WHERE account_id = ? AND status = 'ACTIVE'", Long.class, a);
        Callable<Reply> replace = () -> httpPost(fx.admin(), base(a, e.card()) + "/statements/" + first + "/replace",
                "{\"periodStart\":\"2026-12-15\",\"cutDate\":\"2026-12-19\",\"statementTotal\":2000,\"reason\":\"fix\",\"idempotencyKey\":\"race-repl-" + System.nanoTime() + "\"}");
        Callable<Reply> register = () -> httpPost(fx.admin(), base(a, e.card()) + "/statements", stmt("2026-12-16", "2026-12-18", "race-reg-" + System.nanoTime()));
        List<Future<Reply>> both = pool.invokeAll(List.of(replace, register));
        pool.shutdown();
        assertThat(both.get(0).get().status()).as(both.get(0).get().body().toString()).isEqualTo(201);
        assertThat(both.get(1).get().code()).isEqualTo("STATEMENT_PERIOD_OVERLAP");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM card_statements WHERE account_id = ? AND status = 'ACTIVE'", Integer.class, a)).isEqualTo(1);
    }

    @Test
    void eligibleCardPaymentsSubtractTheWithdrawalsOfAllFunds() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long payment = jdbc.queryForObject("SELECT id FROM account_transfers WHERE account_id = ? AND to_financial_account_id = ? AND amount = 200000", Long.class, a, e.card());
        long f1 = fund(admin, a, "Pago 1", "CONTINGENCY", "FAMILY", null);
        long f2 = fund(admin, a, "Pago 2", "CONTINGENCY", "FAMILY", null);
        for (long f : new long[]{f1, f2}) {
            ok(mv(admin, a, f, "OPENING_BALANCE", "300000", "2026-12-01", null));
            assertThat(httpPatch(admin, funds(a) + "/" + f, "{\"version\":0,\"cardFinancialAccountId\":" + e.card() + "}").status()).isEqualTo(200);
        }
        assertThat(eligible(admin, a, f1, null).get("payments").get(0).get("remaining").decimalValue()).isEqualByComparingTo("200000");
        long w1 = ok(mv(admin, a, f1, "WITHDRAWAL", "150000", "2026-12-19", ",\"cardPaymentTransferId\":" + payment));
        JsonNode v2 = eligible(admin, a, f2, null);
        assertThat(v2.get("payments").get(0).get("referenced").decimalValue()).isEqualByComparingTo("150000");     // withdrawals of OTHER funds count
        assertThat(v2.get("payments").get(0).get("remaining").decimalValue()).isEqualByComparingTo("50000");
        long w2 = ok(mv(admin, a, f2, "WITHDRAWAL", "50000", "2026-12-19", ",\"cardPaymentTransferId\":" + payment));
        assertThat(eligible(admin, a, f1, null).get("payments").size()).isZero();                                    // fully referenced
        assertThat(eligible(admin, a, f2, w2).get("payments").get(0).get("remaining").decimalValue()).isEqualByComparingTo("50000");   // replacing: its own reference is released
        assertThat(cancel(admin, a, f1, w1, "free").status()).isEqualTo(200);
        assertThat(eligible(admin, a, f2, null).get("payments").get(0).get("remaining").decimalValue()).isEqualByComparingTo("150000");
        assertThat(eligible(admin, a, f2, w2).get("payments").get(0).get("remaining").decimalValue()).isEqualByComparingTo("200000");
        long plain = fund(admin, a, "Sin tarjeta", "CONTINGENCY", "FAMILY", null);
        assertThat(eligible(admin, a, plain, null).get("payments").size()).isZero();
        assertThat(httpGet(fx.outsider(), funds(a) + "/" + f1 + "/eligible-card-payments").status()).isIn(403, 404);
    }

    private JsonNode eligible(Actor who, long a, long fund, Long replacing) throws Exception {
        Reply r = httpGet(who, funds(a) + "/" + fund + "/eligible-card-payments" + (replacing == null ? "" : "?replacingMovementId=" + replacing));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    @Test
    void calendarTransitionAndTermsInsideADeclaredPeriod() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        String t1 = "{\"effectiveFrom\":\"2026-12-01\",\"cutRule\":\"FIXED_DAY\",\"cutDay\":15,\"dueRule\":\"DAYS_AFTER_CUT\",\"dueDays\":20,\"idempotencyKey\":\"cal-terms-001\"}";
        assertThat(httpPost(admin, base(a, e.card()) + "/terms", t1).status()).isEqualTo(201);
        assertThat(httpPost(admin, base(a, e.card()) + "/terms", t1.replace("2026-12-01", "2026-12-20").replace("\"cutDay\":15", "\"cutDay\":30").replace("cal-terms-001", "cal-terms-002")).status()).isEqualTo(201);
        JsonNode periods = httpGet(admin, base(a, e.card()) + "/billing-periods").body().get("periods");
        assertThat(periods.size()).isGreaterThanOrEqualTo(2);
        for (int i = 1; i < periods.size(); i++) {
            assertThat(periods.get(i).get("periodStart").asText()).isEqualTo(java.time.LocalDate.parse(periods.get(i - 1).get("cut").get("date").asText()).plusDays(1).toString());
        }
        assertThat(periods.toString()).contains("TRANSITION_BILLING_PERIOD");
        // a version cannot start inside a declared statement period
        assertThat(httpPost(admin, base(a, e.card()) + "/statements", stmt("2026-12-21", "2026-12-25", "cal-stmt-0001")).status()).isEqualTo(422);   // cut after today is rejected
        assertThat(httpPost(admin, base(a, e.card()) + "/statements", stmt("2026-12-15", "2026-12-19", "cal-stmt-0002")).status()).isEqualTo(201);
        Reply inside = httpPost(admin, base(a, e.card()) + "/terms", t1.replace("2026-12-01", "2026-12-20").replace("\"cutDay\":15", "\"cutDay\":10").replace("cal-terms-001", "cal-terms-003"));
        assertThat(inside.status()).isEqualTo(422);
        today("2026-12-18");
        Reply insideDeclared = httpPost(admin, base(a, e.card()) + "/terms", t1.replace("2026-12-01", "2026-12-17").replace("\"cutDay\":15", "\"cutDay\":10").replace("cal-terms-001", "cal-terms-004"));
        assertThat(insideDeclared.code()).isIn("CARD_TERMS_INVALID", "CARD_TERMS_OVERLAP");
    }
}
