package com.easyfinance.liquidity;

import com.easyfinance.periods.PeriodsJwtITSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * EF-08 IT support: real JWT, business clock fixed at 2026-12-20, synthetic data only. {@link #seedLegacy} inserts, with plain SQL (no EF-08 tables), a
 * realistic account: debit/credit/cash/wallet payment methods, incomes, SIMPLE expenses, an INSTALLMENT purchase with its debt, a debt payment with the
 * generated DEBT_PAYMENT expense, an EF-03 reconciliation (PAYMENT_PLUS_EXCESS) and an ALREADY_WITHHELD payment.
 */
public abstract class LiquidityITSupport extends PeriodsJwtITSupport {

    public static final ObjectMapper JSON = new ObjectMapper();

    public record Reply(int status, JsonNode body) {
        public String code() {
            return body.path("code").asText("");
        }
    }

    public record Legacy(long accountId, long p1, long p2, long pmCash, long pmDebit, long pmCredit, long pmWallet, long expCat, long incCat,
                         long installmentDebt, long manualDebt, long incomeNoDestination, long installmentPayment, long reconciledPayment, long withheldPayment, long salary, long reconciledOriginal) {
    }

    @BeforeEach
    void clockAt20() {
        clock.today.set(LocalDate.of(2026, 12, 20));
    }

    protected static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    protected void today(String date) {
        clock.today.set(d(date));
    }

    // ------------------------------------------------------------------------------------------------ http

    protected Reply read(MockHttpServletResponse r) throws Exception {
        String text = r.getContentAsString();
        return new Reply(r.getStatus(), text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text));
    }

    protected Reply httpGet(Actor who, String url) throws Exception {
        return read(mvc.perform(get(url).header("Authorization", who.bearer())).andReturn().getResponse());
    }

    protected Reply httpPost(Actor who, String url, String body) throws Exception {
        return read(mvc.perform(post(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse());
    }

    protected Reply httpPut(Actor who, String url, String body) throws Exception {
        return read(mvc.perform(put(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse());
    }

    protected Reply httpPatch(Actor who, String url, String body) throws Exception {
        return read(mvc.perform(patch(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse());
    }

    protected static String api(long accountId) {
        return "/api/v1/accounts/" + accountId;
    }

    // ------------------------------------------------------------------------------------------------ rows

    protected long method(long accountId, String type) {
        long n = System.nanoTime();
        return jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,'ACTIVE') RETURNING id", Long.class,
                accountId, type + n, (type + n).toLowerCase(), type);
    }

    protected long expense(long accountId, long cat, long pm, long participant, int amount, String date, String state, String type, String status) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) "
                + "VALUES (?,?,?,?,?,?,'COP',?,?,?,?) RETURNING id", Long.class, accountId, cat, pm, participant, "Expense " + date + " " + amount, amount, d(date), state, status, type);
    }

    protected long incomeRow(long accountId, long cat, long participant, int amount, String date, String status) {
        return jdbc.queryForObject("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,'COP',?,?) RETURNING id",
                Long.class, accountId, cat, participant, "Income " + date + " " + amount, amount, d(date), status);
    }

    protected long debt(long accountId, long participant, String source, Long originExpense, String name, int total, String state) {
        if (originExpense == null) {
            return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state) VALUES (?,?,'MANUAL',?,?,?,?,?,?) RETURNING id",
                    Long.class, accountId, participant, name, total, total, total, d("2026-01-01"), state);
        }
        return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, origin_expense_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, installment_count, installment_amount, installment_currency, start_date, state) "
                + "VALUES (?,?,?,'INSTALLMENT_EXPENSE',?,?,?,?,3,?,'COP',?,?) RETURNING id", Long.class, accountId, participant, originExpense, name, total, total, total, total / 3, d("2026-12-15"), state);
    }

    protected long debtPayment(long accountId, long debt, long participant, int amount, String date, String treatment) {
        return jdbc.queryForObject("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, payment_date, capital_amount, interest_amount, cashflow_treatment) VALUES (?,?,?,'INSTALLMENT',?,?,?,0,?) RETURNING id",
                Long.class, accountId, debt, participant, amount, d(date), amount, treatment);
    }

    protected long generatedExpense(long accountId, long cat, long pm, long participant, int amount, String date, long debt, long payment) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type, source_debt_payment_id, source_debt_id) "
                + "VALUES (?,?,?,?,?,?,'COP',?,'PAID','ACTIVE','SIMPLE','DEBT_PAYMENT',?,?) RETURNING id", Long.class, accountId, cat, pm, participant, "Generated " + date, amount, d(date), payment, debt);
    }

    protected void reconcile(long accountId, long expense, long payment, String treatment, long userId) {
        jdbc.update("UPDATE expenses SET reconciled_debt_payment_id = ?, reconciliation_difference_treatment = ?, reconciled_at = NOW(), reconciled_by = ? WHERE account_id = ? AND id = ?",
                payment, treatment, userId, accountId, expense);
    }

    /** Legacy (pre EF-08) data, SQL only. Dates: pre-opening history (<= 2026-12-14) and movements 12-15..12-19. */
    protected Legacy seedLegacy(Fx fx) {
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        long p2 = fx.member().participantId();
        long cash = method(a, "CASH");
        long debit = method(a, "DEBIT_CARD");
        long credit = method(a, "CREDIT_CARD");
        long wallet = method(a, "DIGITAL_WALLET");
        long expCat = category(a, "EXPENSE");
        long incCat = category(a, "INCOME");
        // pre-opening history (ignored by balances)
        incomeRow(a, incCat, p1, 500_000, "2026-12-01", "ACTIVE");
        expense(a, expCat, debit, p1, 80_000, "2026-12-05", "PAID", "SIMPLE", "ACTIVE");
        expense(a, expCat, credit, p1, 40_000, "2026-11-20", "PAID", "SIMPLE", "ACTIVE");
        expense(a, expCat, debit, p1, 30_000, "2026-12-14", "PAID", "SIMPLE", "ACTIVE"); // closing day of the opening balance: not computable
        // post-opening movements
        long salary = incomeRow(a, incCat, p1, 2_000_000, "2026-12-16", "ACTIVE");          // salary: destination assigned by the test
        long noDestination = incomeRow(a, incCat, p2, 10_000, "2026-12-17", "ACTIVE");
        incomeRow(a, incCat, p1, 777_777, "2026-12-17", "CANCELLED");
        expense(a, expCat, debit, p1, 100_000, "2026-12-16", "PAID", "SIMPLE", "ACTIVE");
        expense(a, expCat, credit, p1, 300_000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        expense(a, expCat, cash, p2, 20_000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        expense(a, expCat, debit, p1, 99_999, "2026-12-17", "PENDING", "SIMPLE", "ACTIVE");
        expense(a, expCat, debit, p1, 55_555, "2026-12-17", "PAID", "SIMPLE", "CANCELLED");
        expense(a, expCat, wallet, p2, 7_000, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");   // method without financial account: unassigned
        // installments: the purchase (credit card) is a debt, not a movement; the payment is paid with the debit card and has a generated expense
        long purchase = expense(a, expCat, credit, p1, 600_000, "2026-12-15", "PAID", "INSTALLMENT", "ACTIVE");
        long installmentDebt = debt(a, p1, "INSTALLMENT_EXPENSE", purchase, "Compra a cuotas", 600_000, "ACTIVE");
        long installmentPayment = debtPayment(a, installmentDebt, p1, 200_000, "2026-12-18", "CASH_OUTFLOW");
        generatedExpense(a, expCat, debit, p1, 200_000, "2026-12-18", installmentDebt, installmentPayment);
        // EF-03: manual expense reconciled with a manual debt payment (PAYMENT_PLUS_EXCESS: payment 400k + excess 50k = 450k, once) + generated expense
        long manualDebt = debt(a, p1, "MANUAL", null, "Hipoteca", 5_000_000, "ACTIVE");
        long original = expense(a, expCat, debit, p1, 450_000, "2026-12-18", "PAID", "SIMPLE", "ACTIVE");
        long reconciledPayment = debtPayment(a, manualDebt, p1, 400_000, "2026-12-18", "CASH_OUTFLOW");
        generatedExpense(a, expCat, credit, p1, 400_000, "2026-12-18", manualDebt, reconciledPayment); // generated twin (must not count)
        reconcile(a, original, reconciledPayment, "PAYMENT_PLUS_EXCESS", fx.admin().userId());
        // ALREADY_WITHHELD: no cash effect anywhere
        long withheld = debtPayment(a, manualDebt, p1, 80_000, "2026-12-18", "ALREADY_WITHHELD");
        return new Legacy(a, p1, p2, cash, debit, credit, wallet, expCat, incCat, installmentDebt, manualDebt, noDestination, installmentPayment, reconciledPayment, withheld, salary, original);
    }



    // ------------------------------------------------------------------------------------------------ EF-08 scenario

    /** The financial accounts and ids of {@link #setupEf08}. */
    public record Ef08(Legacy legacy, long bank, long cash, long card) {
    }

    protected long financialAccount(Actor admin, long accountId, String name, String kind, Long owner) throws Exception {
        Reply r = httpPost(admin, api(accountId) + "/financial-accounts", "{\"name\":\"" + name + "\",\"kind\":\"" + kind + "\"" + (owner == null ? "" : ",\"ownerParticipantId\":" + owner) + "}");
        org.assertj.core.api.Assertions.assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body().get("id").asLong();
    }

    protected Reply opening(Actor admin, long accountId, long financialAccountId, String date, String amount) throws Exception {
        return httpPut(admin, api(accountId) + "/financial-accounts/" + financialAccountId + "/opening-balance",
                "{\"balanceDate\":\"" + date + "\",\"amount\":" + amount + ",\"idempotencyKey\":\"open-" + System.nanoTime() + "\"}");
    }

    protected Reply link(Actor admin, long accountId, long paymentMethodId, Long financialAccountId, String effectiveFrom) throws Exception {
        return httpPut(admin, api(accountId) + "/payment-methods/" + paymentMethodId + "/financial-account",
                "{\"financialAccountId\":" + financialAccountId + (effectiveFrom == null ? "" : ",\"effectiveFrom\":\"" + effectiveFrom + "\"") + "}");
    }

    protected Reply transfer(Actor who, long accountId, long from, long to, String amount, String date) throws Exception {
        return httpPost(who, api(accountId) + "/transfers", "{\"fromFinancialAccountId\":" + from + ",\"toFinancialAccountId\":" + to + ",\"amount\":" + amount
                + ",\"transferDate\":\"" + date + "\",\"idempotencyKey\":\"tr-" + System.nanoTime() + "\"}");
    }

    /**
     * Legacy fixture + EF-08 configuration: bank (owner admin), cash (household) and credit card (owner admin) with openings at the close of 2026-12-14
     * (1_000_000 / 100_000 / debt 500_000); debit -> bank and cash -> cash, credit -> card (links effective 2026-12-15, explicit); the salary is assigned to the bank;
     * transfers bank -> cash 50_000 (12-18) and bank -> card 200_000 (12-19). The wallet method stays unlinked.
     */
    protected Ef08 setupEf08(Fx fx) throws Exception {
        Legacy l = seedLegacy(fx);
        long a = fx.accountId();
        long bank = financialAccount(fx.admin(), a, "Bank " + System.nanoTime(), "BANK_ACCOUNT", fx.admin().participantId());
        long cash = financialAccount(fx.admin(), a, "Cash " + System.nanoTime(), "CASH", null);
        long card = financialAccount(fx.admin(), a, "Card " + System.nanoTime(), "CREDIT_CARD", fx.admin().participantId());
        org.assertj.core.api.Assertions.assertThat(opening(fx.admin(), a, bank, "2026-12-14", "1000000").status()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(opening(fx.admin(), a, cash, "2026-12-14", "100000").status()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(opening(fx.admin(), a, card, "2026-12-14", "500000").status()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(link(fx.admin(), a, l.pmDebit(), bank, "2026-12-15").status()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(link(fx.admin(), a, l.pmCash(), cash, "2026-12-15").status()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(link(fx.admin(), a, l.pmCredit(), card, "2026-12-15").status()).isEqualTo(200);
        jdbc.update("UPDATE incomes SET financial_account_id = ? WHERE id = ?", bank, l.salary());
        org.assertj.core.api.Assertions.assertThat(transfer(fx.admin(), a, bank, cash, "50000", "2026-12-18").status()).isEqualTo(201);
        org.assertj.core.api.Assertions.assertThat(transfer(fx.admin(), a, bank, card, "200000", "2026-12-19").status()).isEqualTo(201);
        return new Ef08(l, bank, cash, card);
    }

    protected BigDecimal balanceOf(Actor who, long accountId, long financialAccountId, String asOf) throws Exception {
        Reply r = httpGet(who, api(accountId) + "/financial-accounts/" + financialAccountId + "/balance" + (asOf == null ? "" : "?asOf=" + asOf));
        org.assertj.core.api.Assertions.assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        return bd(r.body().get("computedBalance"));
    }

    protected Reply liquidity(Actor who, long accountId, String query) throws Exception {
        return httpGet(who, api(accountId) + "/liquidity" + (query == null ? "" : "?" + query));
    }

    protected int auditCount(long accountId, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = ?", Integer.class, accountId, type);
    }

    protected int auditTotal(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ?", Integer.class, accountId);
    }

    // ------------------------------------------------------------------------------------------------ analytics snapshot (non regression)

    private static final String[] ANALYTICS = {
            "/analytics/cashflow-summary?from=2026-11-01&to=2026-12-31",
            "/analytics/cashflow?from=2026-11-01&to=2026-12-31&groupBy=MONTH",
            "/analytics/cashflow?from=2026-12-01&to=2026-12-31&groupBy=DAY",
            "/analytics/cashflow?from=2026-11-01&to=2026-12-31&groupBy=MONTH&periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15",
            "/analytics/monthly-summary?year=2026&month=12",
            "/analytics/monthly-summary?year=2026&month=12&periodType=RETROSPECTIVE_CYCLE&cycleStartDay=15",
            "/analytics/expense-summary?from=2026-11-01&to=2026-12-31",
            "/analytics/expenses-by-payment-method?from=2026-11-01&to=2026-12-31",
            "/analytics/expenses-by-payment-method-type?from=2026-11-01&to=2026-12-31",
            "/analytics/expenses-by-category?from=2026-11-01&to=2026-12-31",
            "/analytics/incomes-by-category?from=2026-11-01&to=2026-12-31",
            "/analytics/debt-summary",
            "/analytics/debts?from=2026-11-01&to=2026-12-31&groupBy=MONTH"
    };

    /** The analytics responses of an account, ids/names/timestamps removed (they depend on the run), as one deterministic JSON document. */
    protected com.fasterxml.jackson.databind.node.ObjectNode analyticsSnapshot(Actor who, long accountId) throws Exception {
        var out = JSON.createObjectNode();
        for (String path : ANALYTICS) {
            // legacy meaning of the monthly summary = income by received date; the default basis is now the financial period (reception month + 1)
            String legacyPath = path.contains("monthly-summary") ? path + "&incomeBasis=RECEIVED" : (path.contains("incomes-by-category") || path.contains("cashflow-summary")) ? path + "&incomeBasis=RECEIVED" : path;
            Reply r = httpGet(who, api(accountId) + legacyPath);
            var node = JSON.createObjectNode();
            node.put("status", r.status());
            node.set("body", normalize(r.body()));
            out.set(path, node);
        }
        return out;
    }

    private static JsonNode normalize(JsonNode node) {
        if (node.isObject()) {
            var copy = JSON.createObjectNode();
            node.fields().forEachRemaining(e -> {
                String k = e.getKey();
                if (!k.matches("(?i).*(id|name|generatedat|createdat|updatedat)$") || k.equalsIgnoreCase("paid")) {
                    copy.set(k, normalize(e.getValue()));
                }
            });
            return copy;
        }
        if (node.isArray()) {
            var copy = JSON.createArrayNode();
            node.forEach(x -> copy.add(normalize(x)));
            return copy;
        }
        return node;
    }

    protected static BigDecimal bd(JsonNode node) {
        return new BigDecimal(node.asText("0")).stripTrailingZeros();
    }

    protected static BigDecimal bd(String s) {
        return new BigDecimal(s).stripTrailingZeros();
    }
}

