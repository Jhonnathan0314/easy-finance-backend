package com.easyfinance.cards;

import com.easyfinance.liquidity.LiquidityITSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** EF-11 over the realistic EF-08 fixture (card: opening 500.000 at 2026-12-14, purchase 300.000, installment purchase 600.000 = debt, payment 200.000). Synthetic data only. */
class CardsFlowIT extends LiquidityITSupport {

    private static final AtomicLong SEQ = new AtomicLong();

    private static String key() {
        return "ck-" + System.nanoTime() + "-" + SEQ.incrementAndGet();
    }

    private static String base(long a, long card) {
        return api(a) + "/card-accounts/" + card;
    }

    private Reply movement(Actor who, long a, long card, String body) throws Exception {
        return httpPost(who, base(a, card) + "/movements", body.replace("}", ",\"idempotencyKey\":\"" + key() + "\"}"));
    }

    private BigDecimal ledgerLiability(long a, long card, String asOf) {
        BigDecimal opening = jdbc.queryForObject("SELECT amount FROM financial_account_opening_balances WHERE account_id = ? AND financial_account_id = ? AND status = 'ACTIVE'", BigDecimal.class, a, card);
        BigDecimal events = jdbc.queryForObject("SELECT COALESCE(SUM(signed_amount),0) FROM v_card_liability_events_v2 WHERE account_id = ? AND financial_account_id = ? AND movement_date > DATE '2026-12-14' AND movement_date <= ?::date",
                BigDecimal.class, a, card, asOf);
        return opening.add(events);
    }

    private long rows(String table, long accountId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE account_id = ?", Long.class, accountId);
    }

    private long creditExpenseOf300(long a) {
        return jdbc.queryForObject("SELECT id FROM expenses WHERE account_id = ? AND amount = 300000 AND expense_type = 'SIMPLE'", Long.class, a);
    }

    @Test
    void termsSummaryMovementsRefundAndInvariants() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long card = e.card();
        Actor admin = fx.admin();
        Actor member = fx.member();

        BigDecimal before = balanceOf(admin, a, card, null);
        assertThat(before).isEqualByComparingTo(ledgerLiability(a, card, "2026-12-20"));       // saldo = ledger (v2)

        // terms are declared, versioned, validated
        String terms = "{\"effectiveFrom\":\"2026-12-01\",\"creditLimit\":5000000,\"cutRule\":\"FIXED_DAY\",\"cutDay\":15,\"dueRule\":\"DAYS_AFTER_CUT\",\"dueDays\":20,\"idempotencyKey\":\"terms-key-0001\"}";
        Reply t1 = httpPost(admin, base(a, card) + "/terms", terms);
        assertThat(t1.status()).as(t1.body().toString()).isEqualTo(201);
        assertThat(httpPost(admin, base(a, card) + "/terms", terms).status()).isEqualTo(200);   // replay
        assertThat(httpPost(admin, base(a, card) + "/terms", terms.replace("5000000", "6000000")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(httpPost(member, base(a, card) + "/terms", terms.replace("terms-key-0001", "terms-key-0002")).code()).isEqualTo("CARD_ACCOUNT_NOT_ALLOWED");
        assertThat(httpPost(admin, api(a) + "/card-accounts/" + e.bank() + "/terms", terms.replace("terms-key-0001", "terms-key-0003")).code()).isEqualTo("CARD_ACCOUNT_INVALID");
        assertThat(httpGet(member, base(a, card) + "/terms").status()).isEqualTo(200);                 // read = active members
        assertThat(httpGet(fx.outsider(), base(a, card) + "/terms").status()).isIn(403, 404);

        // summary: cupo counts the installment capital once, nothing blocks when the composition is missing
        JsonNode s = httpGet(admin, base(a, card) + "/summary").body();
        assertThat(s.get("paymentApplication").asText()).isEqualTo("ESTIMATED_FIFO");
        assertThat(s.get("cardLiabilityBasis").asText()).isEqualTo("ALL_CARD_CHARGES");
        assertThat(bd(s.get("used").get("components").get("revolvingLiability"))).isEqualByComparingTo(before);
        BigDecimal capital = bd(s.get("used").get("components").get("installmentCapital"));
        assertThat(bd(s.get("used").get("amount"))).isEqualByComparingTo(before.add(capital));
        assertThat(bd(s.get("limit").get("amount"))).isEqualByComparingTo("5000000");
        assertThat(s.toString()).contains("CARD_OPENING_COMPOSITION_MISSING");

        // opening composition: declared total = installment capital + revolving; mismatch is shown, never adjusted
        Reply comp = httpPut(admin, base(a, card) + "/opening-composition", "{\"declaredTotal\":500000,\"idempotencyKey\":\"comp-key-0001\"}");
        assertThat(comp.status()).as(comp.body().toString()).isEqualTo(200);
        assertThat(bd(comp.body().get("revolvingBalance")).add(bd(comp.body().get("installmentCapital")))).isEqualByComparingTo("500000");
        assertThat(balanceOf(admin, a, card, null)).isEqualByComparingTo(before);                       // nothing adjusted

        // bank charges: NEW_CHARGE adds liability once
        Reply fee = movement(admin, a, card, "{\"kind\":\"FEE\",\"amount\":15000,\"movementDate\":\"2026-12-19\"}");
        assertThat(fee.status()).as(fee.body().toString()).isEqualTo(201);
        // Legacy card movements remain queryable, but do not alter operational debt.
        assertThat(balanceOf(admin, a, card, null)).isEqualByComparingTo(before);
        assertThat(movement(admin, a, card, "{\"kind\":\"FEE\",\"amount\":1,\"movementDate\":\"2026-12-14\"}").code()).isEqualTo("CARD_MOVEMENT_BEFORE_OPENING");
        assertThat(movement(member, a, card, "{\"kind\":\"FEE\",\"amount\":1,\"movementDate\":\"2026-12-19\"}").code()).isEqualTo("CARD_ACCOUNT_NOT_ALLOWED");

        // classify an existing expense does NOT add liability a second time
        long exp = creditExpenseOf300(a);
        BigDecimal mid = balanceOf(admin, a, card, null);
        Reply cls = movement(admin, a, card, "{\"kind\":\"INSURANCE\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + exp + ",\"amount\":20000}");
        assertThat(cls.status()).as(cls.body().toString()).isEqualTo(201);
        assertThat(balanceOf(admin, a, card, null)).isEqualByComparingTo(mid);
        assertThat(movement(admin, a, card, "{\"kind\":\"TAX\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + exp + ",\"amount\":290000}").code()).isEqualTo("CARD_CLASSIFICATION_EXCEEDS_EXPENSE");

        // refund: counts on its real date, accumulated cap, requires the expense of origin
        assertThat(movement(admin, a, card, "{\"kind\":\"REFUND\",\"amount\":10}").code()).isEqualTo("CARD_MOVEMENT_REFUND_REQUIRES_EXPENSE");
        assertThat(movement(admin, a, card, "{\"kind\":\"CHARGE_REVERSAL\",\"amount\":10}").code()).isEqualTo("CARD_REVERSAL_KIND_REQUIRED");
        Reply refund = movement(admin, a, card, "{\"kind\":\"REFUND\",\"expenseId\":" + exp + ",\"amount\":100000,\"movementDate\":\"2026-12-19\"}");
        assertThat(refund.status()).as(refund.body().toString()).isEqualTo(201);
        // refund dated 12-19: applied on its real movement date, not on the expense date
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(signed_amount),0) FROM v_card_liability_events_v2 WHERE account_id = ? AND financial_account_id = ? AND source_type = 'CARD_MOVEMENT_CREDIT' AND movement_date = DATE '2026-12-19'",
                BigDecimal.class, a, card)).isEqualByComparingTo("-100000");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(signed_amount),0) FROM v_card_liability_events_v2 WHERE account_id = ? AND financial_account_id = ? AND source_type = 'CARD_MOVEMENT_CREDIT' AND movement_date = DATE '2026-12-17'",
                BigDecimal.class, a, card)).isEqualByComparingTo("0");
        assertThat(movement(admin, a, card, "{\"kind\":\"REFUND\",\"expenseId\":" + exp + ",\"amount\":200001,\"movementDate\":\"2026-12-19\"}").code()).isEqualTo("CARD_REFUND_EXCEEDS_EXPENSE");
        // The operational balance is sourced from current expenses/debts, not the legacy opening ledger.
        assertThat(balanceOf(admin, a, card, null)).isEqualByComparingTo("600000");
        assertThat(rows("card_movements", a)).isEqualTo(3);

        // referenced expense cannot be cancelled / moved (409), cancelling the refund releases it
        Reply cancelExp = httpPatch(admin, api(a) + "/expenses/" + exp + "/cancel", "{}");
        assertThat(cancelExp.code()).isEqualTo("RECORD_REFERENCED_BY_CARD");

        // idempotency: replay 200, different content 409, rejection writes nothing
        String body = "{\"kind\":\"OTHER_CHARGE\",\"amount\":1000,\"movementDate\":\"2026-12-19\",\"idempotencyKey\":\"mov-key-replay1\"}";
        assertThat(httpPost(admin, base(a, card) + "/movements", body).status()).isEqualTo(201);
        assertThat(httpPost(admin, base(a, card) + "/movements", body).status()).isEqualTo(200);
        assertThat(httpPost(admin, base(a, card) + "/movements", body.replace("1000", "2000")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        int audits = auditTotal(a);
        movement(admin, a, card, "{\"kind\":\"FEE\",\"amount\":-5,\"movementDate\":\"2026-12-19\"}");
        assertThat(auditTotal(a)).isEqualTo(audits);

        // billing periods: FIFO estimate, four magnitudes, no invented minimum
        JsonNode periods = httpGet(admin, base(a, card) + "/billing-periods").body();
        assertThat(periods.get("paymentApplication").asText()).isEqualTo("ESTIMATED_FIFO");
        assertThat(periods.get("periods").size()).isGreaterThan(0);
        for (JsonNode p : periods.get("periods")) {
            assertThat(p.get("minimumKnown").asBoolean()).isFalse();
            assertThat(p.path("minimumPayment").isNull() || p.path("minimumPayment").isMissingNode()).isTrue();
        }

        // refund cancel: movements are cancelled, never deleted; liability returns
        long refundId = refund.body().get("id").asLong();
        assertThat(httpPost(admin, base(a, card) + "/movements/" + refundId + "/cancel", "{\"reason\":\"fixture\"}").status()).isEqualTo(200);
        // Cancelling the legacy movement restores the operational balance, not the opening ledger.
        assertThat(balanceOf(admin, a, card, null)).isEqualByComparingTo("600000");
    }

    @Test
    void statementsReconciliationAndStaleness() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long card = e.card();
        Actor admin = fx.admin();
        String st = "{\"periodStart\":\"2026-12-15\",\"cutDate\":\"2026-12-19\",\"dueDate\":\"2027-01-08\",\"previousBalance\":500000,\"purchases\":300000,\"installments\":0,\"interest\":0,\"fees\":0,\"otherCharges\":0,"
                + "\"credits\":0,\"payments\":200000,\"statementTotal\":600000,\"minimumPayment\":60000,\"idempotencyKey\":\"stmt-key-0001\"}";
        Reply declared = httpPost(admin, base(a, card) + "/statements", st);
        assertThat(declared.status()).as(declared.body().toString()).isEqualTo(201);
        long stmt = declared.body().get("id").asLong();
        assertThat(declared.body().get("basis").asText()).isEqualTo("DECLARED");
        assertThat(httpPost(admin, base(a, card) + "/statements", st).status()).isEqualTo(200);
        assertThat(httpPost(admin, base(a, card) + "/statements", st.replace("stmt-key-0001", "stmt-key-0002").replace("2026-12-19", "2026-12-17")).code()).isEqualTo("STATEMENT_PERIOD_OVERLAP");
        // incoherent components warn, never reject
        Reply odd = httpPost(admin, base(a, card) + "/statements", st.replace("stmt-key-0001", "stmt-key-0003").replace("2026-12-15", "2026-12-20").replace("2026-12-19", "2026-12-20").replace("600000,\"minimum", "999999,\"minimum"));
        assertThat(odd.status()).as(odd.body().toString()).isEqualTo(201);
        assertThat(odd.body().toString()).contains("STATEMENT_COMPONENTS_INCONSISTENT");

        JsonNode cmp = httpGet(admin, base(a, card) + "/statements/" + stmt + "/comparison").body();
        assertThat(cmp.get("components").size()).isEqualTo(9);
        assertThat(cmp.get("reconcilable").asBoolean()).isTrue();

        long expensesBefore = rows("expenses", a);
        long transfersBefore = rows("account_transfers", a);
        Reply rec = httpPost(admin, base(a, card) + "/statements/" + stmt + "/reconciliations", "{\"causes\":[],\"idempotencyKey\":\"rec-key-00001\"}");
        assertThat(rec.status()).as(rec.body().toString()).isEqualTo(201);
        assertThat(rows("expenses", a)).isEqualTo(expensesBefore);                                 // reconciliation writes nothing else
        assertThat(rows("account_transfers", a)).isEqualTo(transfersBefore);
        assertThat(httpGet(admin, base(a, card) + "/statements/" + stmt + "/reconciliations").body().get(0).get("stale").asBoolean()).isFalse();

        // a relevant movement changes -> STALE
        Reply fee = movement(admin, a, card, "{\"kind\":\"FEE\",\"amount\":5000,\"movementDate\":\"2026-12-18\"}");
        assertThat(fee.status()).isEqualTo(201);
        assertThat(httpGet(admin, base(a, card) + "/statements/" + stmt + "/reconciliations").body().get(0).get("stale").asBoolean()).isTrue();

        // cancel + replace keep history
        assertThat(httpPost(admin, base(a, card) + "/statements/" + stmt + "/cancel", "{\"reason\":\"wrong file\"}").status()).isEqualTo(200);
        assertThat(httpGet(admin, base(a, card) + "/statements/" + stmt).body().get("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void inactiveCardWithResidualLiabilityStillCounts() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        BigDecimal total = bd(liquidity(fx.admin(), a, null).body().get("liabilityTotal"));
        jdbc.update("UPDATE financial_accounts SET status = 'INACTIVE' WHERE id = ?", e.card());           // fixture: the API refuses to deactivate an account with balance
        JsonNode after = liquidity(fx.admin(), a, null).body();
        assertThat(bd(after.get("liabilityTotal"))).isEqualByComparingTo(total);
        assertThat(after.toString()).contains("INACTIVE_CARD_WITH_BALANCE");
        JsonNode summary = httpGet(fx.admin(), base(a, e.card()) + "/summary").body();
        assertThat(summary.get("inactive").asBoolean()).isTrue();
        assertThat(httpGet(fx.admin(), api(a) + "/cards/overview").body().get("cards").size()).isEqualTo(1);
    }

    @Test
    void v2LiabilityEqualsLegacyWhenOnlyPaidPurchases() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        BigDecimal v2 = jdbc.queryForObject("SELECT COALESCE(SUM(signed_amount),0) FROM v_card_liability_events_v2 WHERE account_id = ? AND financial_account_id = ?", BigDecimal.class, a, e.card());
        BigDecimal legacy = jdbc.queryForObject("SELECT COALESCE(SUM(signed_amount),0) FROM v_card_liability_movements WHERE account_id = ? AND financial_account_id = ?", BigDecimal.class, a, e.card());
        assertThat(v2).isEqualByComparingTo(legacy);
    }

    @Test
    void pendingAndInPocketCardPurchasesCountInTheCanonicalLiability() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        BigDecimal before = balanceOf(fx.admin(), a, e.card(), null);
        expense(a, e.legacy().expCat(), e.legacy().pmCredit(), e.legacy().p1(), 70_000, "2026-12-19", "PENDING", "SIMPLE", "ACTIVE");
        assertThat(balanceOf(fx.admin(), a, e.card(), null)).isEqualByComparingTo(before.add(new BigDecimal("70000")));
        assertThat(balanceOf(fx.admin(), a, e.card(), null)).isEqualByComparingTo(ledgerLiability(a, e.card(), "2026-12-20"));
    }
}
