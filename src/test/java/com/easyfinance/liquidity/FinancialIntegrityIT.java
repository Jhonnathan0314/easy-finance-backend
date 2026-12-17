package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-09 integrity correction (V42): (1) debts / receivables are not counted before they exist (EXACT dates only, uncertain origins untouched), snapshots reconcile with the
 * flows; (2) the ACTIVE references to one income / expense cannot exceed it (422 CASH_REFERENCE_EXCEEDS_RECORD), also under concurrency; (3) existing inconsistent data is only
 * warned about; (4) a referenced income / expense cannot be cancelled or reduced below what is referenced (409 RECORD_REFERENCED_BY_CASH_MOVEMENTS).
 */
class FinancialIntegrityIT extends LiquidityITSupport {

    // ------------------------------------------------------------------------------------------------ helpers

    private long plainDebt(long a, long p, String name, int remaining, String startDate) {
        return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state) VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, a, p, name, remaining, remaining, remaining, d(startDate));
    }

    private long interestOnlyDebt(long a, long p, String name, int total, String start) {
        return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, p, name, total, total, total, d(start));
    }

    private void initial(long a, long debt, int amount, String date, String precision) {
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',?,?,?,'NONE','ACTIVE')",
                a, debt, amount, date == null ? null : d(date), precision);
    }

    private long receivable(long a, long p, String name, int outstanding) {
        return receivable(a, p, name, outstanding, null, "UNKNOWN");
    }

    /** A receivable whose ledger is consistent: its single OPENING_BALANCE movement carries the amount, with the given date precision. */
    private long receivable(long a, long p, String name, int outstanding, String date, String precision) {
        long cp = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,?,?) RETURNING id", Long.class, a, name, name.toLowerCase() + System.nanoTime());
        long id = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,?,'ACTIVE',?,?) RETURNING id",
                Long.class, a, cp, p, name, outstanding, outstanding);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect) VALUES (?,?,'OPENING_BALANCE',?,0,?,?,'NONE')",
                a, id, outstanding, date == null ? null : d(date), precision);
        return id;
    }

    private JsonNode position(Fx fx, String asOf) throws Exception {
        Reply r = httpGet(fx.admin(), api(fx.accountId()) + "/analytics/financial-position" + (asOf == null ? "" : "?asOf=" + asOf));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private BigDecimal debtsAt(Fx fx, String asOf) throws Exception {
        return bd(position(fx, asOf).get("components").get("debtsPrincipal"));
    }

    private BigDecimal receivablesAt(Fx fx, String asOf) throws Exception {
        return bd(position(fx, asOf).get("components").get("receivablesPrincipal"));
    }

    private JsonNode flows(Fx fx, String query) throws Exception {
        Reply r = httpGet(fx.admin(), api(fx.accountId()) + "/analytics/financial-flows?" + query);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return r.body();
    }

    private List<String> codes(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get("code").asText()));
        return out;
    }

    /** A bank account with an opening balance at the close of 2026-12-14 so the snapshots exist (no payment method links are needed here). */
    private long bank(Fx fx) throws Exception {
        long bank = financialAccount(fx.admin(), fx.accountId(), "Bank " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        assertThat(opening(fx.admin(), fx.accountId(), bank, "2026-12-14", "1000000").status()).isEqualTo(200);
        return bank;
    }

    // ------------------------------------------------------------------------------------------------ 1. historical reconstruction

    @Test
    void debtsAndReceivablesAreNotCountedBeforeTheyExistAndSnapshotsReconcileWithFlows() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        bank(fx);
        // existing before the whole period: counted at every date
        plainDebt(a, p, "Vieja", 5000, "2026-11-01");
        // plain manual debt born on 12-17 (start_date, no INITIAL_PRINCIPAL), interest-only debt born on 12-18 (INITIAL_PRINCIPAL EXACT), receivable opened on 12-16 (EXACT)
        plainDebt(a, p, "Mitad de periodo", 1000, "2026-12-17");
        long io = interestOnlyDebt(a, p, "Solo intereses", 700, "2026-01-01");
        initial(a, io, 700, "2026-12-18", "EXACT");
        receivable(a, p, "Juan", 200, "2026-12-16", "EXACT");

        assertThat(debtsAt(fx, "2026-12-16")).isEqualByComparingTo("5000");
        assertThat(debtsAt(fx, "2026-12-17")).isEqualByComparingTo("6000");
        assertThat(debtsAt(fx, "2026-12-18")).isEqualByComparingTo("6700");
        assertThat(debtsAt(fx, null)).isEqualByComparingTo("6700");
        assertThat(receivablesAt(fx, "2026-12-15")).isEqualByComparingTo("0");
        assertThat(receivablesAt(fx, "2026-12-16")).isEqualByComparingTo("200");

        // snapshots vs flows over the whole period and day by day: nothing is left unexplained, the creation of a debt is an explained non cash movement
        for (String range : new String[]{"from=2026-12-15&to=2026-12-20", "from=2026-12-17&to=2026-12-17", "from=2026-12-15&to=2026-12-16", "from=2026-12-18&to=2026-12-19"}) {
            JsonNode nw = flows(fx, range).get("total").get("financialNetWorthChange");
            assertThat(nw.get("bySnapshots").isNull()).as(range).isFalse();
            assertThat(bd(nw.get("unexplained"))).as(range + " " + nw).isEqualByComparingTo("0");
        }
        JsonNode whole = flows(fx, "from=2026-12-15&to=2026-12-20").get("total").get("financialNetWorthChange");
        assertThat(bd(whole.get("bySnapshots").get("delta"))).isEqualByComparingTo("-1500");   // -1000 - 700 + 200
        assertThat(codes(whole.get("explanations"))).contains("NON_CASH_MOVEMENTS");
        // the origin shows up in the events (informative class), nothing else changes
        Reply events = httpGet(fx.admin(), api(a) + "/analytics/financial-events?from=2026-12-17&to=2026-12-17&economicClass=NON_CASH_OR_UNDATED&size=50");
        assertThat(events.body().get("content").toString()).contains("DEBT_ORIGIN");
    }

    @Test
    void installmentDebtIsReversedOnceAtTheDateOfItsPurchase() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        bank(fx);
        long cat = category(a, "EXPENSE");
        long credit = method(a, "CREDIT_CARD");
        long purchase = expense(a, cat, credit, p, 600_000, "2026-12-17", "PAID", "INSTALLMENT", "ACTIVE");
        debt(a, p, "INSTALLMENT_EXPENSE", purchase, "Compra a cuotas", 600_000, "ACTIVE");   // start_date 2026-12-15, purchase 12-17: the purchase date rules
        assertThat(debtsAt(fx, "2026-12-16")).isEqualByComparingTo("0");
        assertThat(debtsAt(fx, "2026-12-17")).isEqualByComparingTo("600000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_debt_principal_changes WHERE account_id = ?", Integer.class, a)).isEqualTo(1);   // no second reversal
        JsonNode nw = flows(fx, "from=2026-12-15&to=2026-12-20").get("total").get("financialNetWorthChange");
        // A paid installment purchase remains a historical consumption without an opening-ledger card offset.
        assertThat(bd(nw.get("unexplained"))).isEqualByComparingTo("-600000");
        assertThat(bd(nw.get("bySnapshots").get("delta"))).isEqualByComparingTo("-1200000");
    }

    @Test
    void uncertainOriginsKeepTheirTreatmentAndAreOnlyAnnounced() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        bank(fx);
        // don Victor: 30M without date + 20M approximate, start_date long ago; and a receivable whose opening has no date
        long victor = interestOnlyDebt(a, p, "Don Victor", 50_000_000, "2026-01-01");
        initial(a, victor, 30_000_000, null, "UNKNOWN");
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'ADDITIONAL_DISBURSEMENT',20000000,DATE '2026-03-01','APPROXIMATE','NONE','ACTIVE')", a, victor);
        receivable(a, p, "Sin fecha", 900, null, "UNKNOWN");
        // the figure never changes at any date, today included
        for (String asOf : new String[]{"2026-12-01", "2026-12-16", "2026-12-20", null}) {
            JsonNode pos = position(fx, asOf);
            assertThat(bd(pos.get("components").get("debtsPrincipal"))).as(String.valueOf(asOf)).isEqualByComparingTo("50000000");
            assertThat(bd(pos.get("components").get("receivablesPrincipal"))).isEqualByComparingTo("900");
            assertThat(codes(pos.get("limitations"))).doesNotContain("DEBT_ORIGIN_DATE_UNCERTAIN", "RECEIVABLE_ORIGIN_DATE_UNCERTAIN");   // informative: completeness is not driven by it
        }
        assertThat(codes(position(fx, "2026-12-16").get("dataWarnings"))).contains("DEBT_ORIGIN_DATE_UNCERTAIN", "RECEIVABLE_ORIGIN_DATE_UNCERTAIN");
        assertThat(position(fx, null).get("dataWarnings")).isEmpty();      // today: the origin is irrelevant
        JsonNode body = flows(fx, "from=2026-12-15&to=2026-12-20");
        assertThat(codes(body.get("dataWarnings"))).contains("DEBT_ORIGIN_DATE_UNCERTAIN");
        assertThat(bd(body.get("total").get("financialNetWorthChange").get("unexplained"))).isEqualByComparingTo("0");
        assertThat(codes(body.get("limitations"))).doesNotContain("DEBT_ORIGIN_DATE_UNCERTAIN", "RECEIVABLE_ORIGIN_DATE_UNCERTAIN");
    }

    // ------------------------------------------------------------------------------------------------ 2. accumulated references

    private String movement(String type, String capital, String interest, String ref, long id, String key) {
        return "{\"idempotencyKey\":\"" + key + "\",\"movement\":{\"type\":\"" + type + "\",\"capitalAmount\":" + capital + ",\"interestAmount\":" + interest
                + ",\"date\":\"2026-12-17\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"NONE\",\"cashNoneReason\":\"ALREADY_RECORDED_ELSEWHERE\",\"cashReferenceKind\":\"" + ref + "\",\"cashReferenceId\":" + id + "}}";
    }

    private Reply lend(Fx fx, long rec, long expense, String amount, String key) throws Exception {
        return httpPost(fx.admin(), api(fx.accountId()) + "/receivables/" + rec + "/movements", movement("DISBURSEMENT", amount, "0", "EF_EXPENSE", expense, key));
    }

    private Reply collect(Fx fx, long rec, long income, String capital, String interest, String key) throws Exception {
        return httpPost(fx.admin(), api(fx.accountId()) + "/receivables/" + rec + "/movements", movement("COLLECTION", capital, interest, "EF_INCOME", income, key));
    }

    private Reply loanFrom(Fx fx, long debt, long income, String amount, String key) {
        try {
            return httpPost(fx.admin(), api(fx.accountId()) + "/debts/" + debt + "/capital-movements", "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":" + amount
                    + ",\"movementDate\":\"2026-12-17\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"NONE\",\"cashNoneReason\":\"ALREADY_RECORDED_ELSEWHERE\",\"cashReference\":{\"kind\":\"EF_INCOME\",\"id\":" + income
                    + "},\"idempotencyKey\":\"" + key + "\"}");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void accumulatedReferencesToAnExpenseCannotExceedItReplacementsAndCancellationsFreeTheRoom() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long cash = method(a, "CASH");
        long expense = expense(a, cat, cash, p, 1000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long other = expense(a, cat, cash, p, 50, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long r1 = receivable(a, p, "Uno", 1);
        long r2 = receivable(a, p, "Dos", 1);
        Reply first = lend(fx, r1, expense, "600", "lend-key-0001");
        assertThat(first.status()).as(first.body().toString()).isEqualTo(201);
        // another receivable pointing to the same expense counts too (accumulated over ALL the active movements)
        Reply over = lend(fx, r2, expense, "600", "lend-key-0002");
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(over.body().get("message").asText()).contains("1000").contains("600");
        Reply second = lend(fx, r2, expense, "400", "lend-key-0003");
        assertThat(second.status()).as(second.body().toString()).isEqualTo(201);
        // exactly full: a replay of an accepted request is NOT validated against itself
        Reply replay = lend(fx, r1, expense, "600", "lend-key-0001");
        assertThat(replay.status()).isEqualTo(200);
        // another expense is not affected, another account's references never count
        assertThat(lend(fx, r1, other, "50", "lend-key-0004").status()).isEqualTo(201);
        assertThat(lend(fx, r1, other, "1", "lend-key-0005").code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        // preview tells the same without writing
        Reply preview = httpPost(fx.admin(), api(a) + "/receivables/" + r1 + "/movements/preview", "{\"movement\":" + movement("DISBURSEMENT", "1", "0", "EF_EXPENSE", expense, "x").split("\"movement\":")[1]);
        assertThat(preview.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        // replacing a movement frees its own amount: 400 -> 450 does not fit (600 + 450), 400 -> 400 does, and 400 -> 350 does
        long m2 = second.body().get("movement").get("id").asLong();
        String replaceUrl = api(a) + "/receivables/" + r2 + "/movements/" + m2 + "/replace";
        Reply tooBig = httpPost(fx.admin(), replaceUrl, "{\"idempotencyKey\":\"repl-key-0001\",\"reason\":\"corrige el monto\",\"movement\":" + movement("DISBURSEMENT", "450", "0", "EF_EXPENSE", expense, "x").split("\"movement\":")[1]);
        assertThat(tooBig.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(jdbc.queryForObject("SELECT status FROM receivable_movements WHERE id = ?", String.class, m2)).isEqualTo("ACTIVE");   // atomic: nothing changed
        Reply smaller = httpPost(fx.admin(), replaceUrl, "{\"idempotencyKey\":\"repl-key-0002\",\"reason\":\"corrige el monto\",\"movement\":" + movement("DISBURSEMENT", "350", "0", "EF_EXPENSE", expense, "x").split("\"movement\":")[1]);
        assertThat(smaller.status()).as(smaller.body().toString()).isEqualTo(201);
        // cancelling frees the room: 600 + 350 = 950, so 50 fit and 51 do not
        assertThat(lend(fx, r2, expense, "51", "lend-key-0006").code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        long m1 = first.body().get("movement").get("id").asLong();
        Reply cancel = httpPost(fx.admin(), api(a) + "/receivables/" + r1 + "/movements/" + m1 + "/cancel", "{\"idempotencyKey\":\"canc-key-0001\",\"reason\":\"era otro prestamo\"}");
        assertThat(cancel.status()).as(cancel.body().toString()).isEqualTo(200);
        assertThat(lend(fx, r2, expense, "650", "lend-key-0007").status()).isEqualTo(201);
    }

    @Test
    void accumulatedReferencesToAnIncomeCountLoansAndCollectionsTogether() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long inc = category(a, "INCOME");
        long income = incomeRow(a, inc, p, 400, "2026-12-17", "ACTIVE");
        long debt = interestOnlyDebt(a, p, "Prestamo", 100, "2026-01-01");
        initial(a, debt, 100, null, "UNKNOWN");
        long rec = receivable(a, p, "Cobro", 1000);
        assertThat(loanFrom(fx, debt, income, "300", "loan-key-0001").status()).isEqualTo(201);
        Reply over = collect(fx, rec, income, "100", "20", "coll-key-0001");               // capital + interest count: 300 + 120 > 400
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(collect(fx, rec, income, "80", "20", "coll-key-0002").status()).isEqualTo(201);     // 300 + 100 = 400
        // the same code for a loan received once the income is full (debts side)
        Reply loanOver = loanFrom(fx, debt, income, "1", "loan-key-0002");
        assertThat(loanOver.status()).isEqualTo(422);
        assertThat(loanOver.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Integer.class, debt)).isEqualTo(2);
        // a cancelled income or one of another kind is not a valid reference
        long cancelled = incomeRow(a, inc, p, 400, "2026-12-17", "CANCELLED");
        assertThat(loanFrom(fx, debt, cancelled, "1", "loan-key-0003").status()).isEqualTo(422);
    }

    @Test
    void concurrentRegistrationsAgainstTheSameRecordOnlyFitWhatFits() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long inc = category(a, "INCOME");
        long expense = expense(a, cat, method(a, "CASH"), p, 1000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long income = incomeRow(a, inc, p, 1000, "2026-12-17", "ACTIVE");
        int threads = 6;
        List<Long> receivables = new ArrayList<>();
        List<Long> debts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            receivables.add(receivable(a, p, "R" + i, 1));
            long debt = interestOnlyDebt(a, p, "D" + i, 100, "2026-01-01");
            initial(a, debt, 100, null, "UNKNOWN");
            debts.add(debt);
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads * 2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Reply>> lent = new ArrayList<>();
        List<Future<Reply>> loans = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            lent.add(pool.submit(() -> {
                go.await();
                return lend(fx, receivables.get(n), expense, "400", "conc-lend-" + n + System.nanoTime());
            }));
            loans.add(pool.submit(() -> {
                go.await();
                return loanFrom(fx, debts.get(n), income, "400", "conc-loan-" + n + System.nanoTime());
            }));
        }
        go.countDown();
        int lentOk = 0;
        int loansOk = 0;
        for (Future<Reply> f : lent) {
            Reply r = f.get();
            assertThat(r.status()).as(r.body().toString()).isIn(201, 422);
            lentOk += r.status() == 201 ? 1 : 0;
        }
        for (Future<Reply> f : loans) {
            Reply r = f.get();
            assertThat(r.status()).as(r.body().toString()).isIn(201, 422);
            loansOk += r.status() == 201 ? 1 : 0;
        }
        pool.shutdown();
        assertThat(lentOk).isEqualTo(2);
        assertThat(loansOk).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(capital_amount),0) FROM receivable_movements WHERE cash_reference_id = ? AND status = 'ACTIVE'", BigDecimal.class, expense)).isEqualByComparingTo("800");
    }

    // ------------------------------------------------------------------------------------------------ 3. existing inconsistent data

    @Test
    void existingInconsistentReferencesAreWarnedAboutAndNeverRewritten() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long inc = category(a, "INCOME");
        long cash = method(a, "CASH");
        long expense = expense(a, cat, cash, p, 1000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long cancelledExpense = expense(a, cat, cash, p, 500, "2026-12-17", "PAID", "SIMPLE", "CANCELLED");
        long income = incomeRow(a, inc, p, 100, "2026-12-17", "ACTIVE");
        long r1 = receivable(a, p, "Uno", 1);
        for (int amount : new int[]{700, 700}) {
            jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, movement_date, date_precision, cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id) "
                    + "VALUES (?,?,'DISBURSEMENT',?,DATE '2026-12-17','EXACT','NONE','ALREADY_RECORDED_ELSEWHERE','EF_EXPENSE',?)", a, r1, amount, expense);
        }
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, movement_date, date_precision, cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id) "
                + "VALUES (?,?,'DISBURSEMENT',200,DATE '2026-12-17','EXACT','NONE','ALREADY_RECORDED_ELSEWHERE','EF_EXPENSE',?)", a, r1, cancelledExpense);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id) "
                + "VALUES (?,?,'COLLECTION',90,60,DATE '2026-12-18','EXACT','NONE','ALREADY_RECORDED_ELSEWHERE','EF_INCOME',?)", a, r1, income);
        long beforeRows = jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE account_id = ?", Long.class, a);
        JsonNode body = flows(fx, "from=2026-12-15&to=2026-12-20");
        JsonNode exceeds = null;
        JsonNode unavailable = null;
        for (JsonNode w : body.get("dataWarnings")) {
            if (w.get("code").asText().equals("REFERENCE_AMOUNT_EXCEEDS_RECORD")) {
                exceeds = w;
            }
            if (w.get("code").asText().equals("REFERENCE_RECORD_UNAVAILABLE")) {
                unavailable = w;
            }
        }
        assertThat(exceeds).as(body.get("dataWarnings").toString()).isNotNull();
        assertThat(exceeds.get("details").get("count").asInt()).isEqualTo(2);                                  // the expense (1400 > 1000) and the income (150 > 100)
        assertThat(bd(exceeds.get("details").get("excessAmount"))).isEqualByComparingTo("450");               // 400 + 50
        assertThat(exceeds.get("details").get("expenseIds").get(0).asLong()).isEqualTo(expense);
        assertThat(exceeds.get("details").get("incomeIds").get(0).asLong()).isEqualTo(income);
        assertThat(unavailable).isNotNull();
        assertThat(unavailable.get("details").get("expenseIds").get(0).asLong()).isEqualTo(cancelledExpense);
        // the classification keeps its cap: the whole expense is lending (1000), the whole income is recovered capital 90 + interest 10; no figure was rewritten
        assertThat(bd(body.get("total").get("consumption").get("total"))).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE account_id = ?", Long.class, a)).isEqualTo(beforeRows);
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses WHERE id = ?", BigDecimal.class, expense)).isEqualByComparingTo("1000");
    }

    // ------------------------------------------------------------------------------------------------ 4. editing / cancelling the referenced record

    @Test
    void aReferencedIncomeOrExpenseCannotBeCancelledOrReducedBelowWhatIsReferenced() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long inc = category(a, "INCOME");
        long cash = method(a, "CASH");
        long expense = expense(a, cat, cash, p, 1000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long income = incomeRow(a, inc, p, 400, "2026-12-17", "ACTIVE");
        long free = incomeRow(a, inc, p, 400, "2026-12-17", "ACTIVE");
        long rec = receivable(a, p, "Uno", 1);
        assertThat(lend(fx, rec, expense, "600", "edit-key-0001").status()).isEqualTo(201);
        long debt = interestOnlyDebt(a, p, "Prestamo", 100, "2026-01-01");
        initial(a, debt, 100, null, "UNKNOWN");
        Reply loan = loanFrom(fx, debt, income, "300", "edit-key-0002");
        assertThat(loan.status()).isEqualTo(201);

        String expenseUrl = api(a) + "/expenses/" + expense;
        String expenseBody = "{\"categoryId\":" + cat + ",\"paymentMethodId\":" + cash + ",\"description\":\"gasto\",\"amount\":%s,\"expenseDate\":\"2026-12-17\",\"paymentState\":\"PAID\"}";
        String incomeUrl = api(a) + "/incomes/" + income;
        String incomeBody = "{\"categoryId\":" + inc + ",\"description\":\"ingreso\",\"amount\":%s,\"incomeDate\":\"2026-12-17\"}";
        // reducing below the referenced amount is refused (409), reducing to exactly it or raising is allowed
        Reply low = httpPut(fx.admin(), expenseUrl, String.format(expenseBody, "599"));
        assertThat(low.status()).isEqualTo(409);
        assertThat(low.code()).isEqualTo("RECORD_REFERENCED_BY_CASH_MOVEMENTS");
        assertThat(httpPut(fx.admin(), expenseUrl, String.format(expenseBody, "600")).status()).isEqualTo(200);
        assertThat(httpPut(fx.admin(), expenseUrl, String.format(expenseBody, "900")).status()).isEqualTo(200);
        assertThat(httpPut(fx.admin(), incomeUrl, String.format(incomeBody, "299")).code()).isEqualTo("RECORD_REFERENCED_BY_CASH_MOVEMENTS");
        assertThat(httpPut(fx.admin(), incomeUrl, String.format(incomeBody, "300")).status()).isEqualTo(200);
        // a change that does not touch the amount (description, date) is not affected
        assertThat(httpPut(fx.admin(), incomeUrl, String.format(incomeBody, "300").replace("2026-12-17", "2026-12-18")).status()).isEqualTo(200);
        // cancelling a referenced record is refused; an unreferenced one still cancels (legacy behavior intact)
        Reply cancelExpense = httpPatch(fx.admin(), expenseUrl + "/cancel", "");
        assertThat(cancelExpense.status()).isEqualTo(409);
        assertThat(cancelExpense.code()).isEqualTo("RECORD_REFERENCED_BY_CASH_MOVEMENTS");
        assertThat(httpPatch(fx.admin(), incomeUrl + "/cancel", "").code()).isEqualTo("RECORD_REFERENCED_BY_CASH_MOVEMENTS");
        assertThat(httpPatch(fx.admin(), api(a) + "/incomes/" + free + "/cancel", "").status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT amount FROM incomes WHERE id = ?", BigDecimal.class, income)).isEqualByComparingTo("300");
        // once the references are cancelled the record is free again
        long movement = jdbc.queryForObject("SELECT id FROM receivable_movements WHERE cash_reference_id = ? AND status = 'ACTIVE'", Long.class, expense);
        assertThat(httpPost(fx.admin(), api(a) + "/receivables/" + rec + "/movements/" + movement + "/cancel", "{\"idempotencyKey\":\"canc-key-0002\",\"reason\":\"ya no aplica\"}").status()).isEqualTo(200);
        assertThat(httpPatch(fx.admin(), expenseUrl + "/cancel", "").status()).isEqualTo(204);
    }
}
