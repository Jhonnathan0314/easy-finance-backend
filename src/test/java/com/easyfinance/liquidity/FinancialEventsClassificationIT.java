package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-09 classification matrix (v_financial_events) row by row, over SQL-seeded data and read through the real endpoint. */
class FinancialEventsClassificationIT extends LiquidityITSupport {

    private Map<String, BigDecimal> amountsByClass(Fx fx, String from, String to) throws Exception {
        Reply r = httpGet(fx.admin(), api(fx.accountId()) + "/analytics/financial-events?from=" + from + "&to=" + to + "&size=200");
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        for (JsonNode e : r.body().get("content")) {
            out.merge(e.get("economicClass").asText(), bd(e.get("amount")), BigDecimal::add);
        }
        return out;
    }

    @Test
    void expensesAreConsumptionAndCancelledOrPendingRowsFollowTheirOwnRules() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long inc = category(a, "INCOME");
        long cash = method(a, "CASH");
        long credit = method(a, "CREDIT_CARD");
        expense(a, cat, cash, p, 1000, "2026-12-16", "PAID", "SIMPLE", "ACTIVE");
        expense(a, cat, cash, p, 2000, "2026-12-16", "PENDING", "SIMPLE", "ACTIVE");      // consumption without cash
        expense(a, cat, credit, p, 4000, "2026-12-16", "PAID", "SIMPLE", "ACTIVE");       // consumption; the card liability is a financing of the consumption
        expense(a, cat, cash, p, 8000, "2026-12-16", "PAID", "SIMPLE", "CANCELLED");      // never
        incomeRow(a, inc, p, 16000, "2026-12-16", "ACTIVE");
        incomeRow(a, inc, p, 32000, "2026-12-16", "CANCELLED");                           // never
        Map<String, BigDecimal> by = amountsByClass(fx, "2026-12-16", "2026-12-16");
        assertThat(by.get("CONSUMPTION")).isEqualByComparingTo("7000");
        assertThat(by.get("OPERATING_INCOME")).isEqualByComparingTo("16000");
        assertThat(by).doesNotContainKeys("LOAN_PROCEEDS", "LENDING", "FINANCIAL_INCOME");
        // the pending expense is consumption with NO cash section
        Reply r = httpGet(fx.admin(), api(a) + "/analytics/financial-events?from=2026-12-16&to=2026-12-16&economicClass=CONSUMPTION&size=50");
        int none = 0;
        for (JsonNode e : r.body().get("content")) {
            if (e.get("cashSection").asText().equals("NONE")) {
                none++;
                assertThat(bd(e.get("liquidityDelta"))).isEqualByComparingTo("0");
            }
        }
        assertThat(none).isEqualTo(1);
    }

    @Test
    void cashRecordedElsewhereIsReclassifiedNotRewritten() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p = fx.admin().participantId();
        long cat = category(a, "EXPENSE");
        long inc = category(a, "INCOME");
        long cash = method(a, "CASH");
        // an income that is really a loan received (declared on the capital movement): reclassified as loan proceeds, not operating income
        long income = incomeRow(a, inc, p, 90_000, "2026-12-17", "ACTIVE");
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL','Loan',90000,90000,90000,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, p, d("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id, status) "
                + "VALUES (?,?,'INITIAL_PRINCIPAL',90000,?,'EXACT','NONE','ALREADY_RECORDED_ELSEWHERE','EF_INCOME',?,'ACTIVE')", a, debt, d("2026-12-17"), income);
        // an expense that is really money lent (declared on the receivable movement): reclassified as lending, not consumption
        long expense = expense(a, cat, cash, p, 50_000, "2026-12-17", "PAID", "SIMPLE", "ACTIVE");
        long cp = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,?,?) RETURNING id", Long.class, a, "Ana", "ana");
        long rec = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, disbursed_principal_registered, principal_outstanding) VALUES (?,?,?,'A Ana','ACTIVE',50000,50000) RETURNING id", Long.class, a, cp, p);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, movement_date, date_precision, cash_effect, cash_none_reason, cash_reference_kind, cash_reference_id) "
                + "VALUES (?,?,'DISBURSEMENT',50000,?,'EXACT','NONE','ALREADY_RECORDED_ELSEWHERE','EF_EXPENSE',?)", a, rec, d("2026-12-17"), expense);
        Map<String, BigDecimal> by = amountsByClass(fx, "2026-12-17", "2026-12-17");
        assertThat(by.get("LOAN_PROCEEDS")).isEqualByComparingTo("90000");
        assertThat(by.get("LENDING")).isEqualByComparingTo("50000");
        assertThat(by).doesNotContainKeys("OPERATING_INCOME", "CONSUMPTION");
        // the original rows are untouched
        assertThat(jdbc.queryForObject("SELECT amount FROM incomes WHERE id = ?", BigDecimal.class, income)).isEqualByComparingTo("90000");
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("ACTIVE");
        // and the reclassification is consistent: nothing is counted twice in the net worth change
        JsonNode flows = httpGet(fx.admin(), api(a) + "/analytics/financial-flows?from=2026-12-17&to=2026-12-17").body();
        assertThat(bd(flows.get("total").get("consumption").get("total"))).isEqualByComparingTo("0");
        assertThat(bd(flows.get("total").get("income").get("total"))).isEqualByComparingTo("0");
    }
}
