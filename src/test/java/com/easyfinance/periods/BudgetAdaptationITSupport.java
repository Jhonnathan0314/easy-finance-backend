package com.easyfinance.periods;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** COR-04B IT support: the account-1 scenario on synthetic data, HTTP helpers with a real JWT and business-data fingerprints. */
abstract class BudgetAdaptationITSupport extends PeriodsJwtITSupport {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String[] DATA_TABLES = {"sub_budgets", "budget_impacts", "expenses", "incomes", "debts", "debt_payments", "categories", "payment_methods"};

    record Seed(long accountId, long category, long paymentMethod, Map<YearMonth, Long> budgetIds, long debtPaidDec, long debtFuture) {
        long id(int year, int month) {
            return budgetIds.get(YearMonth.of(year, month));
        }
    }

    record Reply(int status, JsonNode body) {
        String code() {
            return body.path("code").asText("");
        }
    }

    protected static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    protected void today(String date) {
        clock.today.set(d(date));
    }

    // ------------------------------------------------------------------------------------------------ seeding

    /**
     * Calendar budgets for the labels first..last (56 = 2024-01..2028-08 in the real account). December 2026 gets 32 active MANUAL sub-budgets and 4 active
     * DEBT_DERIVED ones with PAID impacts whose debt payments are dated 2026-12-01..03; every later budget is empty: one INACTIVE derived sub-budget with a
     * CANCELLED impact. Plus expenses and incomes around the transition dates.
     */
    protected Seed seed(long accountId, long participant, YearMonth first, YearMonth last) {
        long category = category(accountId, "EXPENSE");
        long pm = jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                accountId, "Cash" + System.nanoTime(), "cash" + System.nanoTime(), "CASH", "ACTIVE");
        Map<YearMonth, Long> ids = new LinkedHashMap<>();
        for (YearMonth ym = first; !ym.isAfter(last); ym = ym.plusMonths(1)) {
            ids.put(ym, jdbc.queryForObject("INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end) VALUES (?,?,?,?,'ACTIVE','CALENDAR_MONTH',?,?) RETURNING id",
                    Long.class, accountId, ym.getYear(), ym.getMonthValue(), "B " + ym, java.sql.Date.valueOf(ym.atDay(1)), java.sql.Date.valueOf(ym.atEndOfMonth())));
        }
        long debtPaid = debt(accountId, participant, "Paid in december");
        long debtFuture = debt(accountId, participant, "Cancelled future");
        YearMonth dec = YearMonth.of(2026, 12);
        for (Map.Entry<YearMonth, Long> e : ids.entrySet()) {
            YearMonth ym = e.getKey();
            long budget = e.getValue();
            if (ym.equals(dec)) {
                for (int i = 0; i < 32; i++) {
                    jdbc.update("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type) VALUES (?,?,?,?,?,'ACTIVE','MANUAL')",
                            accountId, budget, category, "Manual " + i, 100_000 + i * 1000);
                }
                for (int i = 0; i < 4; i++) {
                    long debt = i == 0 ? debtPaid : debt(accountId, participant, "Dec derived " + i);
                    long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type, debt_id) VALUES (?,?,?,?,?,'ACTIVE','DEBT_DERIVED',?) RETURNING id",
                            Long.class, accountId, budget, category, "Debt " + i, 500_000, debt);
                    jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, paid_amount, status) VALUES (?,?,?,?,?,?,?,?,'PAID')",
                            accountId, budget, sub, debt, 2026, 12, 500_000, 500_000);
                    payment(accountId, debt, participant, "2026-12-0" + (i % 3 + 1));
                }
            } else if (ym.isAfter(dec)) {
                long sub = jdbc.queryForObject("INSERT INTO sub_budgets (account_id, budget_id, category_id, name, planned_amount, status, source_type, debt_id) VALUES (?,?,?,?,?,'INACTIVE','DEBT_DERIVED',?) RETURNING id",
                        Long.class, accountId, budget, category, "Future derived", 300_000, debtFuture);
                jdbc.update("INSERT INTO budget_impacts (account_id, budget_id, sub_budget_id, debt_id, period_year, period_month, expected_amount, paid_amount, status) VALUES (?,?,?,?,?,?,?,0,'CANCELLED')",
                        accountId, budget, sub, debtFuture, ym.getYear(), ym.getMonthValue(), 300_000);
            }
        }
        long incomeCategory = category(accountId, "INCOME");
        for (String date : List.of("2026-11-20", "2026-12-02", "2026-12-14", "2026-12-20", "2027-01-05", "2027-01-20")) {
            jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                    accountId, incomeCategory, participant, "Income " + date, 1_000_000, "COP", d(date), "ACTIVE");
        }
        // 2026-12-02 / 12-10 belong to the short December; 12-20 and 2027-01-05 to the first cycle (12-15..01-14); 2027-01-20 to the second
        for (String date : List.of("2026-11-25", "2026-12-02", "2026-12-10", "2026-12-12", "2026-12-20", "2026-12-31", "2027-01-05", "2027-01-20")) {
            jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    accountId, category, pm, participant, "Expense " + date, 10_000, "COP", d(date), "PAID", "ACTIVE", "SIMPLE");
        }
        return new Seed(accountId, category, pm, ids, debtPaid, debtFuture);
    }

    protected long debt(long accountId, long participant, String name) {
        return jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state) VALUES (?,?,'MANUAL',?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, accountId, participant, name, 5_000_000, 4_000_000, 5_000_000, d("2026-01-01"));
    }

    protected long payment(long accountId, long debt, long participant, String date) {
        return jdbc.queryForObject("INSERT INTO debt_payments (account_id, debt_id, participant_id, payment_type, amount, payment_date, capital_amount, interest_amount) VALUES (?,?,?,'INSTALLMENT',?,?,?,0) RETURNING id",
                Long.class, accountId, debt, participant, 500_000, d(date), 500_000);
    }

    /** Account with its own admin, calendar budgets of [first, last] and the pending validity (day 15, 2027-01) configured at 2026-12-11. */
    protected Fx scenario(YearMonth first, YearMonth last, Seed[] out) throws Exception {
        today("2026-12-11");
        Fx fx = fixture();
        Seed seed = seed(fx.accountId(), participantOf(fx.admin()), first, last);
        if (out != null) {
            out[0] = seed;
        }
        Reply config = putJson(fx.admin(), "/api/v1/accounts/" + fx.accountId() + "/period-config", "{\"cycleStartDay\":15,\"effectiveYear\":2027,\"effectiveMonth\":1}");
        assertThat(config.status()).as(config.body().toString()).isEqualTo(200);
        return fx;
    }

    protected long participantOf(Actor actor) {
        return actor.participantId();
    }

    // ------------------------------------------------------------------------------------------------ http

    protected Reply read(MockHttpServletResponse r) throws Exception {
        String text = r.getContentAsString();
        return new Reply(r.getStatus(), text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text));
    }

    protected Reply putJson(Actor who, String url, String body) throws Exception {
        return read(mvc.perform(put(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse());
    }

    protected Reply preview(Actor who, long accountId) throws Exception {
        return read(mvc.perform(get(base(accountId) + "/preview").header("Authorization", who.bearer())).andReturn().getResponse());
    }

    protected Reply apply(Actor who, long accountId, String hash) throws Exception {
        return read(mvc.perform(post(base(accountId) + "/apply").header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planHash\":\"" + hash + "\"}")).andReturn().getResponse());
    }

    protected Reply getJson(Actor who, String url) throws Exception {
        return read(mvc.perform(get(url).header("Authorization", who.bearer())).andReturn().getResponse());
    }

    protected static String base(long accountId) {
        return "/api/v1/accounts/" + accountId + "/budgets/period-adaptation";
    }

    protected JsonNode item(JsonNode plan, int year, int month) {
        for (JsonNode n : plan.get("items")) {
            if (n.get("year").asInt() == year && n.get("month").asInt() == month) {
                return n;
            }
        }
        throw new AssertionError("no item " + year + "-" + month);
    }

    // ------------------------------------------------------------------------------------------------ fingerprints

    /** md5 of every row of the account in each business table (budget sub-data, transactions, payments, catalogs). */
    protected Map<String, String> fingerprint(long accountId) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String table : DATA_TABLES) {
            Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS n, md5(COALESCE(string_agg(t::text, '|' ORDER BY t.id), '')) AS h FROM " + table + " t WHERE t.account_id = ?", accountId);
            out.put(table, row.get("n") + ":" + row.get("h"));
        }
        out.put("budgets-identity", jdbc.queryForObject("SELECT COUNT(*) || ':' || md5(COALESCE(string_agg(b.id || '/' || b.year || '/' || b.month || '/' || COALESCE(b.name,'') || '/' || b.status || '/' || b.created_at, '|' ORDER BY b.id), '')) FROM budgets b WHERE b.account_id = ?", String.class, accountId));
        return out;
    }

    /** id -> "type start end" of every budget. */
    protected Map<Long, String> periods(long accountId) {
        Map<Long, String> out = new LinkedHashMap<>();
        jdbc.query("SELECT id, period_type, period_start, period_end FROM budgets WHERE account_id = ? ORDER BY year, month", rs -> {
            out.put(rs.getLong("id"), rs.getString("period_type") + " " + rs.getDate("period_start") + " " + rs.getDate("period_end"));
        }, accountId);
        return out;
    }

    protected String rangeOf(long accountId, int year, int month) {
        return jdbc.queryForObject("SELECT period_type || ' ' || period_start || ' ' || period_end FROM budgets WHERE account_id = ? AND year = ? AND month = ?", String.class, accountId, year, month);
    }

    protected int overlaps(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM budgets a JOIN budgets b ON a.account_id = b.account_id AND a.id < b.id AND a.period_start <= b.period_end AND a.period_end >= b.period_start WHERE a.account_id = ?", Integer.class, accountId);
    }

    protected int auditCount(long accountId, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id = ? AND event_type = ?", Integer.class, accountId, type);
    }

    protected int appliedRows(long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM budget_period_adaptations WHERE account_id = ?", Integer.class, accountId);
    }

    protected List<String> itemSummary(JsonNode plan) {
        List<String> out = new ArrayList<>();
        plan.get("items").forEach(n -> out.add(n.get("year").asInt() + "-" + n.get("month").asInt() + " " + n.get("action").asText()));
        return out;
    }
}
