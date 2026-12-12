package com.easyfinance.funds;

import com.easyfinance.expenses.application.usecase.ExpenseReconciliationUseCase;
import com.easyfinance.shared.domain.ConflictException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-10 accumulated references: utilizations -> expense, TRANSFERRED contributions -> transfer; plus what the referenced records may no longer do (409 stable codes) and the read-only warnings. */
class FundsReferencesIT extends FundsITSupport {

    @Autowired ExpenseReconciliationUseCase reconciliation;
    @Autowired PlatformTransactionManager tx;

    private String expenseBody(Ef08 e, int amount) {
        return "{\"categoryId\":" + e.legacy().expCat() + ",\"paymentMethodId\":" + e.legacy().pmDebit() + ",\"description\":\"gasto\",\"amount\":" + amount + ",\"expenseDate\":\"2026-12-19\",\"paymentState\":\"PAID\"}";
    }

    private JsonNode warnings(JsonNode view, String code) {
        var out = JSON.createArrayNode();
        for (JsonNode w : view.get("dataWarnings")) {
            if (w.get("code").asText().equals(code)) {
                out.add(w);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ expenses
    @Test
    void utilizationsAccumulateUpToTheEffectiveAmountOfTheExpenseAndTheExpenseCannotLoseThem() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long free = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 70_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long f1 = fund(admin, a, "U1", "CONTINGENCY", "FAMILY", null);
        long f2 = fund(admin, a, "U2", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, f1, "OPENING_BALANCE", "500000", "2026-12-01", null));
        ok(mv(admin, a, f2, "OPENING_BALANCE", "500000", "2026-12-01", null));
        long u1 = ok(mv(admin, a, f1, "UTILIZATION", "60000", "2026-12-19", ",\"expenseId\":" + expense));
        // a second fund can cover part of the same expense, the sum is bounded by the effective amount
        Reply over = mv(admin, a, f2, "UTILIZATION", "40001", "2026-12-19", ",\"expenseId\":" + expense);
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");
        assertThat(rows("fund_movements", a)).isEqualTo(3);
        ok(mv(admin, a, f2, "UTILIZATION", "40000", "2026-12-19", ",\"expenseId\":" + expense));
        assertThat(mv(admin, a, f1, "UTILIZATION", "1", "2026-12-19", ",\"expenseId\":" + expense).code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");
        // replacing a utilization does not count itself twice
        assertThat(replace(admin, a, f1, u1, "UTILIZATION", "60000", "2026-12-19", ",\"expenseId\":" + expense).status()).isEqualTo(201);
        JsonNode coverage = httpGet(admin, api(a) + "/expenses/" + expense + "/fund-coverage").body();
        assertThat(bd(coverage.get("covered"))).isEqualByComparingTo("100000");
        assertThat(bd(coverage.get("uncovered"))).isEqualByComparingTo("0");
        assertThat(coverage.get("funds").size()).isEqualTo(2);

        // the referenced expense: cannot be cancelled, cannot be reduced below what is covered, can still be raised or edited without touching the amount
        String url = api(a) + "/expenses/" + expense;
        Reply low = httpPut(admin, url, expenseBody(e, 99_999));
        assertThat(low.status()).isEqualTo(409);
        assertThat(low.code()).isEqualTo("RECORD_REFERENCED_BY_FUND");
        assertThat(httpPut(admin, url, expenseBody(e, 100_000)).status()).isEqualTo(200);
        assertThat(httpPut(admin, url, expenseBody(e, 150_000)).status()).isEqualTo(200);
        assertThat(httpPut(admin, url, expenseBody(e, 100_000)).status()).isEqualTo(200);      // back to exactly what is covered
        Reply cancelExpense = httpPatch(admin, url + "/cancel", "");
        assertThat(cancelExpense.status()).isEqualTo(409);
        assertThat(cancelExpense.code()).isEqualTo("RECORD_REFERENCED_BY_FUND");
        assertThat(jdbc.queryForObject("SELECT status FROM expenses WHERE id = ?", String.class, expense)).isEqualTo("ACTIVE");
        // legacy intact: an expense without references edits and cancels as before
        assertThat(httpPut(admin, api(a) + "/expenses/" + free, expenseBody(e, 10_000)).status()).isEqualTo(200);
        assertThat(httpPatch(admin, api(a) + "/expenses/" + free + "/cancel", "").status()).isEqualTo(204);
        // once the utilizations are cancelled the expense is free again
        for (long m : jdbc.queryForList("SELECT id FROM fund_movements WHERE expense_id = ? AND status = 'ACTIVE'", Long.class, expense)) {
            long fundId = jdbc.queryForObject("SELECT fund_id FROM fund_movements WHERE id = ?", Long.class, m);
            assertThat(cancel(admin, a, fundId, m, "ya no").status()).isEqualTo(200);
        }
        assertThat(httpPut(admin, url, expenseBody(e, 10)).status()).isEqualTo(200);
        assertThat(httpPatch(admin, url + "/cancel", "").status()).isEqualTo(204);
        // a cancelled expense cannot be referenced anymore
        assertThat(mv(admin, a, f1, "UTILIZATION", "5", "2026-12-19", ",\"expenseId\":" + expense).code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
    }

    @Test
    void anEf03ReconciliationThatLowersTheEffectiveAmountBelowTheCoveredAmountIsRefused() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long p = admin.participantId();
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), p, 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long f = fund(admin, a, "R", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, f, "OPENING_BALANCE", "500000", "2026-12-01", null));
        ok(mv(admin, a, f, "UTILIZATION", "80000", "2026-12-19", ",\"expenseId\":" + expense));
        long debt = debt(a, p, "MANUAL", null, "Deuda R", 1_000_000, "ACTIVE");
        long payment = debtPayment(a, debt, p, 50_000, "2026-12-19", "CASH_OUTFLOW");
        TransactionTemplate template = new TransactionTemplate(tx);
        // PAYMENT_PLUS_EXCESS: effective = 100.000 - 50.000 = 50.000 < 80.000 ; PAYMENT_ONLY: effective 0
        for (String treatment : new String[]{"PAYMENT_PLUS_EXCESS", "PAYMENT_ONLY"}) {
            assertThatThrownBy(() -> template.executeWithoutResult(s -> reconciliation.reconcile(a, expense, payment, treatment, admin.userId())))
                    .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("RECORD_REFERENCED_BY_FUND"));
        }
        assertThat(jdbc.queryForObject("SELECT reconciled_debt_payment_id FROM expenses WHERE id = ?", Long.class, expense)).isNull();
    }

    // ------------------------------------------------------------------------------------------------ transfers
    @Test
    void transferredContributionsAccumulateUpToTheTransferAndTheTransferCannotBeCancelledWhileReferenced() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long held = fund(admin, a, "Held", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long held2 = fund(admin, a, "Held2", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long transfer = transferOk(admin, a, e.bank(), e.cash(), "100000", "2026-12-19").body().get("id").asLong();
        long unreferenced = transferOk(admin, a, e.bank(), e.cash(), "1000", "2026-12-19").body().get("id").asLong();
        String ref = ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + transfer;
        long c1 = ok(mv(admin, a, held, "CONTRIBUTION", "60000", "2026-12-19", ref));
        Reply over = mv(admin, a, held2, "CONTRIBUTION", "40001", "2026-12-19", ref);
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");
        ok(mv(admin, a, held2, "CONTRIBUTION", "40000", "2026-12-19", ref));
        // replacing a contribution does not count itself twice: 60.000 -> 60.000 still fits
        assertThat(replace(admin, a, held, c1, "CONTRIBUTION", "60000", "2026-12-19", ref).status()).isEqualTo(201);
        // the transfer cannot be cancelled while active contributions reference it (409), an unreferenced one can (legacy intact)
        Reply blocked = httpPost(admin, api(a) + "/transfers/" + transfer + "/cancel", "{\"reason\":\"error\"}");
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.code()).isEqualTo("TRANSFER_REFERENCED_BY_FUND");
        assertThat(jdbc.queryForObject("SELECT status FROM account_transfers WHERE id = ?", String.class, transfer)).isEqualTo("ACTIVE");
        assertThat(httpPost(admin, api(a) + "/transfers/" + unreferenced + "/cancel", "{\"reason\":\"error\"}").status()).isEqualTo(200);
        // a cancelled transfer cannot be referenced
        assertThat(mv(admin, a, held, "CONTRIBUTION", "1", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + unreferenced).code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
        // cancel every contribution, then the transfer goes
        for (long m : jdbc.queryForList("SELECT id FROM fund_movements WHERE transfer_id = ? AND status = 'ACTIVE'", Long.class, transfer)) {
            long fundId = jdbc.queryForObject("SELECT fund_id FROM fund_movements WHERE id = ?", Long.class, m);
            assertThat(cancel(admin, a, fundId, m, "ya no").status()).isEqualTo(200);
        }
        assertThat(httpPost(admin, api(a) + "/transfers/" + transfer + "/cancel", "{\"reason\":\"error\"}").status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------------------------------------ inconsistent existing references are warnings, never rewritten
    @Test
    void existingInconsistentReferencesAreReportedAsDataWarningsWithoutTouchingData() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 100_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long f = fund(admin, a, "W", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        ok(mv(admin, a, f, "OPENING_BALANCE", "500000", "2026-12-01", null));
        ok(mv(admin, a, f, "UTILIZATION", "100000", "2026-12-19", ",\"expenseId\":" + expense));
        long transfer = transferOk(admin, a, e.bank(), e.cash(), "50000", "2026-12-19").body().get("id").asLong();
        ok(mv(admin, a, f, "CONTRIBUTION", "50000", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + transfer));
        assertThat(httpGet(admin, funds(a) + "/" + f).body().get("dataWarnings").size()).isZero();
        String before = jdbc.queryForList("SELECT to_jsonb(m) j FROM fund_movements m WHERE account_id = " + a + " ORDER BY id").toString();

        // the expense lost value outside the guard (legacy writer, direct SQL): the accumulated utilizations exceed it
        jdbc.update("UPDATE expenses SET amount = 60000 WHERE id = ?", expense);
        JsonNode view = httpGet(admin, funds(a) + "/" + f).body();
        JsonNode exceeds = warnings(view, "FUND_REFERENCE_EXCEEDS_RECORD");
        assertThat(exceeds.size()).isEqualTo(1);
        assertThat(exceeds.get(0).get("details").get("recordId").asLong()).isEqualTo(expense);
        assertThat(bd(exceeds.get(0).get("details").get("referenced"))).isEqualByComparingTo("100000");
        assertThat(bd(exceeds.get(0).get("details").get("recordAmount"))).isEqualByComparingTo("60000");
        assertThat(warnings(availability(admin, a, null).body(), "FUND_REFERENCE_EXCEEDS_RECORD").size()).isEqualTo(1);
        assertThat(warnings(httpGet(admin, api(a) + "/expenses/" + expense + "/fund-coverage").body(), "FUND_REFERENCE_EXCEEDS_RECORD").size()).isEqualTo(1);
        // the expense disappears / the transfer is cancelled behind the fund's back
        jdbc.update("UPDATE expenses SET status = 'CANCELLED' WHERE id = ?", expense);
        jdbc.update("UPDATE account_transfers SET status = 'CANCELLED', cancelled_at = NOW(), cancel_reason = 'direct' WHERE id = ?", transfer);
        view = httpGet(admin, funds(a) + "/" + f).body();
        assertThat(warnings(view, "FUND_REFERENCE_RECORD_UNAVAILABLE").size()).isEqualTo(2);
        assertThat(view.get("dataWarnings").toString()).contains("EXPENSE").contains("TRANSFER");
        // nothing was fixed, nothing blocked: the fund still answers and its movements are untouched
        assertThat(jdbc.queryForList("SELECT to_jsonb(m) j FROM fund_movements m WHERE account_id = " + a + " ORDER BY id").toString()).isEqualTo(before);
        assertThat(balance(admin, a, f)).isEqualByComparingTo(new BigDecimal("450000"));
    }
}
