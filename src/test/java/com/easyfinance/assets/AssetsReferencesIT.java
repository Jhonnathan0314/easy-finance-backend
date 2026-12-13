package com.easyfinance.assets;

import com.easyfinance.expenses.application.usecase.ExpenseReconciliationUseCase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-12 references: the records a capitalization / disposal references cannot be edited or cancelled (409 RECORD_REFERENCED_BY_ASSET), and ONE accumulated guard keeps the reclassifications of an expense / income
 * (asset + money lent + card classification / refund; asset + loan / collection references) below the record, in both directions.
 */
class AssetsReferencesIT extends AssetsITSupport {

    @Autowired ExpenseReconciliationUseCase reconciliation;
    @Autowired PlatformTransactionManager tx;

    private String expenseBody(Ef08 e, long pm, int amount, String date, String description) {
        return "{\"categoryId\":" + e.legacy().expCat() + ",\"paymentMethodId\":" + pm + ",\"description\":\"" + description + "\",\"amount\":" + amount + ",\"expenseDate\":\"" + date + "\",\"paymentState\":\"PAID\"}";
    }

    private String incomeBody(Ef08 e, int amount, String date, String description) {
        return "{\"categoryId\":" + e.legacy().incCat() + ",\"description\":\"" + description + "\",\"amount\":" + amount + ",\"incomeDate\":\"" + date + "\"}";
    }

    private long receivable(long a, long p, int outstanding) {
        long cp = jdbc.queryForObject("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?,?,?) RETURNING id", Long.class, a, "Ana", "ana" + System.nanoTime());
        long id = jdbc.queryForObject("INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,?,'ACTIVE',?,?) RETURNING id",
                Long.class, a, cp, p, "R" + System.nanoTime(), outstanding, outstanding);
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect) VALUES (?,?,'OPENING_BALANCE',?,0,'2026-12-16','EXACT','NONE')",
                a, id, outstanding);
        return id;
    }

    private Reply refMovement(Fx fx, long rec, String type, String capital, String kind, long id) throws Exception {
        return httpPost(fx.admin(), api(fx.accountId()) + "/receivables/" + rec + "/movements", "{\"idempotencyKey\":\"rm-" + System.nanoTime() + "\",\"movement\":{\"type\":\"" + type + "\",\"capitalAmount\":" + capital
                + ",\"interestAmount\":0,\"date\":\"2026-12-17\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"NONE\",\"cashNoneReason\":\"ALREADY_RECORDED_ELSEWHERE\",\"cashReferenceKind\":\"" + kind + "\",\"cashReferenceId\":" + id + "}}");
    }

    @Test
    void aCapitalizedExpenseCannotBeEditedCancelledOrReconciled() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long asset = asset(admin, a, "Casa", "FAMILY", null);
        long expense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 10_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long free = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 10_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long cap = capitalizeOk(admin, a, asset, "IMPROVEMENT", expense, "5000000");
        String url = api(a) + "/expenses/" + expense;
        Reply amount = httpPut(admin, url, expenseBody(e, e.legacy().pmDebit(), 9_000_000, "2026-12-19", "x"));
        assertThat(amount.status()).isEqualTo(409);
        assertThat(amount.code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(httpPut(admin, url, expenseBody(e, e.legacy().pmDebit(), 11_000_000, "2026-12-19", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");        // not even upwards
        assertThat(httpPut(admin, url, expenseBody(e, e.legacy().pmDebit(), 10_000_000, "2026-12-18", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");        // date
        assertThat(httpPut(admin, url, expenseBody(e, e.legacy().pmCash(), 10_000_000, "2026-12-19", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");         // payment method
        assertThat(httpPatch(admin, url + "/cancel", "").code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThatThrownBy(() -> new TransactionTemplate(tx).executeWithoutResult(s -> reconciliation.reconcile(a, expense, e.legacy().reconciledPayment(), "PAYMENT_ONLY", admin.userId())))
                .hasMessageContaining("referenced by an active asset");
        // what does not change the references is free: description / category
        assertThat(httpPut(admin, url, expenseBody(e, e.legacy().pmDebit(), 10_000_000, "2026-12-19", "solo la descripcion")).status()).isEqualTo(200);
        assertThat(httpPut(admin, api(a) + "/expenses/" + free, expenseBody(e, e.legacy().pmDebit(), 9_000_000, "2026-12-19", "libre")).status()).isEqualTo(200);
        assertThat(httpPatch(admin, api(a) + "/expenses/" + free + "/cancel", "").status()).isEqualTo(204);
        // cancelling the capitalization frees the expense
        assertThat(cancelAt(admin, a, asset, "capitalizations", cap, "error").status()).isEqualTo(200);
        assertThat(httpPut(admin, url, expenseBody(e, e.legacy().pmDebit(), 9_000_000, "2026-12-19", "x")).status()).isEqualTo(200);
        // a MAINTENANCE association also protects the record (the reference relies on its amount)
        long maintenance = capitalizeOk(admin, a, asset, "MAINTENANCE", expense, "1000000");
        assertThat(httpPatch(admin, url + "/cancel", "").code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(maintenance).isPositive();
    }

    @Test
    void anIncomeReferencedByADisposalCannotBeEditedOrCancelled() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long asset = asset(admin, a, "Lote", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-02-01", "100000000");
        long income = incomeRow(a, e.legacy().incCat(), admin.participantId(), 80_000_000, "2026-12-19", "ACTIVE");
        long disposal = disposeOk(admin, a, asset, "2026-12-19", "50", "[" + income(income, "80000000") + "]");
        String url = api(a) + "/incomes/" + income;
        assertThat(httpPut(admin, url, incomeBody(e, 70_000_000, "2026-12-19", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(httpPut(admin, url, incomeBody(e, 90_000_000, "2026-12-19", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(httpPut(admin, url, incomeBody(e, 80_000_000, "2026-12-18", "x")).code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(httpPatch(admin, url + "/cancel", "").code()).isEqualTo("RECORD_REFERENCED_BY_ASSET");
        assertThat(httpPut(admin, url, incomeBody(e, 80_000_000, "2026-12-19", "solo la descripcion")).status()).isEqualTo(200);
        assertThat(cancelAt(admin, a, asset, "disposals", disposal, "se libera").status()).isEqualTo(200);
        assertThat(httpPut(admin, url, incomeBody(e, 70_000_000, "2026-12-19", "x")).status()).isEqualTo(200);
    }

    @Test
    void capitalizationAndMoneyLentShareOneAccumulatedGuardInBothDirections() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long asset = asset(admin, a, "Obra", "FAMILY", null);
        long rec = receivable(a, admin.participantId(), 50_000_000);
        // money lent first: 4M of 10M -> only 6M can be capitalized
        long e1 = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 10_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        assertThat(refMovement(fx, rec, "DISBURSEMENT", "4000000", "EF_EXPENSE", e1).status()).isEqualTo(201);
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", e1, "6000001").code()).isEqualTo("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", e1, "6000000");
        // capitalization first: 7M of 10M -> only 3M can still be lent
        long e2 = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 10_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        capitalizeOk(admin, a, asset, "ACQUISITION", e2, "7000000");
        Reply over = refMovement(fx, rec, "DISBURSEMENT", "3000001", "EF_EXPENSE", e2);
        assertThat(over.status()).isEqualTo(422);
        assertThat(over.code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(refMovement(fx, rec, "DISBURSEMENT", "3000000", "EF_EXPENSE", e2).status()).isEqualTo(201);
        // MAINTENANCE does not reclassify: it does not compete with the money lent
        long e3 = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        capitalizeOk(admin, a, asset, "MAINTENANCE", e3, "1000000");
        assertThat(refMovement(fx, rec, "DISBURSEMENT", "1000000", "EF_EXPENSE", e3).status()).isEqualTo(201);
    }

    @Test
    void capitalizationAndCardClassificationOrRefundShareOneAccumulatedGuardInBothDirections() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long asset = asset(admin, a, "Remodelacion", "FAMILY", null);
        String movements = api(a) + "/card-accounts/" + e.card() + "/movements";
        // classification first: 200.000 of 1.000.000 -> only 800.000 can be capitalized
        long c1 = expense(a, e.legacy().expCat(), e.legacy().pmCredit(), admin.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        Reply cls = httpPost(admin, movements, "{\"kind\":\"INSURANCE\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + c1 + ",\"amount\":200000,\"idempotencyKey\":\"cl-" + System.nanoTime() + "\"}");
        assertThat(cls.status()).as(cls.body().toString()).isEqualTo(201);
        assertThat(capitalize(admin, a, asset, "IMPROVEMENT", c1, "800001").code()).isEqualTo("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED");
        capitalizeOk(admin, a, asset, "IMPROVEMENT", c1, "800000");
        // a refund also counts (the refunded part is no longer an expense that can be capitalized)
        long c2 = expense(a, e.legacy().expCat(), e.legacy().pmCredit(), admin.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        Reply refund = httpPost(admin, movements, "{\"kind\":\"REFUND\",\"expenseId\":" + c2 + ",\"amount\":300000,\"movementDate\":\"2026-12-19\",\"idempotencyKey\":\"rf-" + System.nanoTime() + "\"}");
        assertThat(refund.status()).as(refund.body().toString()).isEqualTo(201);
        assertThat(capitalize(admin, a, asset, "ACQUISITION", c2, "700001").code()).isEqualTo("CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED");
        // capitalization first: 700.000 of 1.000.000 -> only 300.000 can be refunded / classified
        long c3 = expense(a, e.legacy().expCat(), e.legacy().pmCredit(), admin.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        capitalizeOk(admin, a, asset, "ACQUISITION", c3, "700000");
        Reply tooMuch = httpPost(admin, movements, "{\"kind\":\"REFUND\",\"expenseId\":" + c3 + ",\"amount\":300001,\"movementDate\":\"2026-12-19\",\"idempotencyKey\":\"rf-" + System.nanoTime() + "\"}");
        assertThat(tooMuch.status()).isEqualTo(409);
        assertThat(tooMuch.code()).isEqualTo("CARD_REFUND_EXCEEDS_EXPENSE");
        assertThat(httpPost(admin, movements, "{\"kind\":\"TAX\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + c3 + ",\"amount\":300001,\"idempotencyKey\":\"cl-" + System.nanoTime() + "\"}").code()).isEqualTo("CARD_CLASSIFICATION_EXCEEDS_EXPENSE");
        assertThat(httpPost(admin, movements, "{\"kind\":\"TAX\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + c3 + ",\"amount\":300000,\"idempotencyKey\":\"cl-" + System.nanoTime() + "\"}").status()).isEqualTo(201);
    }

    @Test
    void disposalAndLoanOrCollectionReferencesShareOneAccumulatedGuardOverTheIncome() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long asset = asset(admin, a, "Finca", "FAMILY", null);
        valuationOk(admin, a, asset, "2026-02-01", "100000000");
        long rec = receivable(a, admin.participantId(), 50_000_000);
        // collection reference first: 6M of 10M -> the disposal can reference 4M
        long i1 = incomeRow(a, e.legacy().incCat(), admin.participantId(), 10_000_000, "2026-12-19", "ACTIVE");
        assertThat(refMovement(fx, rec, "COLLECTION", "6000000", "EF_INCOME", i1).status()).isEqualTo(201);
        assertThat(dispose(admin, a, asset, "2026-12-19", "10", "[" + income(i1, "4000001") + "]").code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        disposeOk(admin, a, asset, "2026-12-19", "10", "[" + income(i1, "4000000") + "]");
        assertThat(refMovement(fx, rec, "COLLECTION", "1", "EF_INCOME", i1).code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");       // the reverse direction
        // disposal first: 10M of 10M -> nothing is left for a collection
        long i2 = incomeRow(a, e.legacy().incCat(), admin.participantId(), 10_000_000, "2026-12-20", "ACTIVE");
        long d2 = disposeOk(admin, a, asset, "2026-12-20", "10", "[" + income(i2, "10000000") + "]");
        assertThat(refMovement(fx, rec, "COLLECTION", "1", "EF_INCOME", i2).code()).isEqualTo("CASH_REFERENCE_EXCEEDS_RECORD");
        assertThat(cancelAt(admin, a, asset, "disposals", d2, "libera").status()).isEqualTo(200);
        assertThat(refMovement(fx, rec, "COLLECTION", "10000000", "EF_INCOME", i2).status()).isEqualTo(201);
    }

    @Test
    void aMemberCanOnlyCapitalizeItsOwnExpensesIntoItsOwnAssets() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor member = fx.member();
        Actor admin = fx.admin();
        long own = asset(member, a, "Mi carro", "INDIVIDUAL", null);
        long adminExpense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        long memberExpense = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), member.participantId(), 1_000_000, "2026-12-19", "PAID", "SIMPLE", "ACTIVE");
        Reply denied = capitalize(member, a, own, "IMPROVEMENT", adminExpense, "1000000");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.code()).isEqualTo("ASSET_OPERATION_NOT_ALLOWED");
        assertThat(capitalize(member, a, own, "IMPROVEMENT", memberExpense, "1000000").status()).isEqualTo(201);
        JsonNode view = assetView(member, a, own);
        assertThat(num(view.get("capitalizedImprovements"))).isEqualByComparingTo("1000000");
    }
}
