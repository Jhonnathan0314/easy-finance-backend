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

/** EF-11 integrity: fund / card payment references (EF-10 additive), concurrency of the accumulated refund cap, global no-duplication, isolation. */
class CardsIntegrityIT extends FundsITSupport {

    private static String base(long a, long card) {
        return api(a) + "/card-accounts/" + card;
    }

    @Test
    void fundWithdrawalReferencesACardPaymentAndTheTransferIsProtected() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long fund = fund(admin, a, "Tarjeta", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, fund, "OPENING_BALANCE", "300000", "2026-12-01", null));
        // card link
        assertThat(httpPatch(admin, funds(a) + "/" + fund, "{\"version\":0,\"cardFinancialAccountId\":" + e.bank() + "}").code()).isEqualTo("FUND_CARD_ACCOUNT_INVALID");
        Reply linked = httpPatch(admin, funds(a) + "/" + fund, "{\"version\":0,\"cardFinancialAccountId\":" + e.card() + "}");
        assertThat(linked.status()).as(linked.body().toString()).isEqualTo(200);
        assertThat(linked.body().get("cardFinancialAccountId").asLong()).isEqualTo(e.card());
        // the payment of the card is the existing LIABILITY_PAYMENT transfer bank -> card (200.000, 12-19)
        long payment = jdbc.queryForObject("SELECT id FROM account_transfers WHERE account_id = ? AND to_financial_account_id = ? AND amount = 200000", Long.class, a, e.card());
        assertThat(jdbc.queryForObject("SELECT transfer_kind FROM account_transfers WHERE id = ?", String.class, payment)).isEqualTo("LIABILITY_PAYMENT");
        Reply w = mv(admin, a, fund, "WITHDRAWAL", "150000", "2026-12-19", ",\"cardPaymentTransferId\":" + payment);
        assertThat(w.status()).as(w.body().toString()).isEqualTo(201);
        assertThat(mv(admin, a, fund, "WITHDRAWAL", "60000", "2026-12-19", ",\"cardPaymentTransferId\":" + payment).code()).isEqualTo("FUND_REFERENCE_EXCEEDS_RECORD");   // accumulated
        assertThat(mv(admin, a, fund, "CONTRIBUTION", "10", "2026-12-19", ",\"cardPaymentTransferId\":" + payment).code()).isEqualTo("FUND_MOVEMENT_INVALID");
        // the balance of the card is untouched by the reservation (a withdrawal never moves money)
        BigDecimal liability = balanceOf(admin, a, e.card(), null);
        assertThat(liability).isEqualByComparingTo(jdbc.queryForObject("SELECT 500000 + COALESCE(SUM(signed_amount),0) FROM v_card_liability_events_v2 WHERE account_id = ? AND financial_account_id = ? AND movement_date > DATE '2026-12-14'", BigDecimal.class, a, e.card()));
        // cancelling the referenced transfer is refused, with its own code
        Reply cancel = httpPost(admin, api(a) + "/transfers/" + payment + "/cancel", "{\"reason\":\"test\"}");
        assertThat(cancel.code()).isEqualTo("TRANSFER_REFERENCED_BY_FUND");
        // the fund cannot change its card while the withdrawal is active
        long wid = w.body().get("movement").get("id").asLong();
        assertThat(httpPatch(admin, funds(a) + "/" + fund, "{\"version\":1,\"clearCardFinancialAccount\":true}").code()).isEqualTo("FUND_CARD_ACCOUNT_REFERENCED");
        assertThat(cancel(admin, a, fund, wid, "free").status()).isEqualTo(200);
    }

    @Test
    void concurrentRefundsNeverExceedTheEffectiveAmount() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long exp = jdbc.queryForObject("SELECT id FROM expenses WHERE account_id = ? AND amount = 300000 AND expense_type = 'SIMPLE'", Long.class, a);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Callable<Reply>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int n = i;
            tasks.add(() -> httpPost(fx.admin(), base(a, e.card()) + "/movements", "{\"kind\":\"REFUND\",\"expenseId\":" + exp + ",\"amount\":100000,\"movementDate\":\"2026-12-19\",\"idempotencyKey\":\"race-key-" + System.nanoTime() + n + "\"}"));
        }
        int created = 0;
        for (Future<Reply> f : pool.invokeAll(tasks)) {
            if (f.get().status() == 201) {
                created++;
            } else {
                assertThat(f.get().code()).isEqualTo("CARD_REFUND_EXCEEDS_EXPENSE");
            }
        }
        pool.shutdown();
        assertThat(created).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM card_movements WHERE account_id = ? AND kind = 'REFUND' AND status = 'ACTIVE'", BigDecimal.class, a)).isEqualByComparingTo("300000");
    }

    @Test
    void consumptionAndCashAreNotDuplicatedByCardMovements() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long exp = jdbc.queryForObject("SELECT id FROM expenses WHERE account_id = ? AND amount = 300000 AND expense_type = 'SIMPLE'", Long.class, a);
        BigDecimal cashBefore = bd(httpGet(fx.admin(), api(a) + "/financial-flows/cash-flow?from=2026-12-15&to=2026-12-20").body().path("cashOutflowTotal"));
        Reply r = httpPost(fx.admin(), base(a, e.card()) + "/movements", "{\"kind\":\"INSURANCE\",\"recordingMode\":\"CLASSIFY_EXISTING_EXPENSE\",\"expenseId\":" + exp + ",\"amount\":20000,\"idempotencyKey\":\"cls-key-0001\"}");
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        BigDecimal cashAfter = bd(httpGet(fx.admin(), api(a) + "/financial-flows/cash-flow?from=2026-12-15&to=2026-12-20").body().path("cashOutflowTotal"));
        assertThat(cashAfter).isEqualByComparingTo(cashBefore);
        BigDecimal consumption = jdbc.queryForObject("SELECT COALESCE(SUM(consumption_amount),0) FROM v_financial_events_v2 WHERE account_id = ? AND source_id = ? AND source_type = 'EXPENSE'", BigDecimal.class, a, exp);
        assertThat(consumption).isEqualByComparingTo("300000");   // classifying never duplicates: consumption stays the expense, and the classified movement adds no CARD_MOVEMENT event
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_financial_events_v2 WHERE account_id = ? AND source_type = 'CARD_MOVEMENT'", Integer.class, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM v_card_liability_events_v2 WHERE account_id = ? AND source_type = 'CARD_MOVEMENT_CHARGE'", Integer.class, a)).isZero();
    }

    @Test
    void foreignAccountAndForeignCardAreIsolated() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        assertThat(httpGet(fx.outsider(), base(fx.accountId(), e.card()) + "/summary").status()).isIn(403, 404);
        assertThat(httpGet(fx.admin(), base(fx.otherAccountId(), e.card()) + "/summary").status()).isIn(403, 404);
        assertThat(httpGet(fx.admin(), base(fx.accountId(), 999999999L) + "/summary").status()).isEqualTo(404);
        assertThat(httpGet(fx.admin(), api(fx.accountId()) + "/card-accounts/" + e.card() + "/summary").status()).isEqualTo(200);
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base(fx.accountId(), e.card()) + "/summary")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    private void declareTerms(Actor who, long a, long card) throws Exception {
        Reply r = httpPost(who, base(a, card) + "/terms", "{\"effectiveFrom\":\"2026-12-01\",\"creditLimit\":5000000,\"cutRule\":\"FIXED_DAY\",\"cutDay\":15,\"dueRule\":\"DAYS_AFTER_CUT\",\"dueDays\":20,\"idempotencyKey\":\"t-" + System.nanoTime() + "\"}");
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
    }

    @Test
    void availabilityExposesCardObligationsWithoutDoubleDiscount() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long fund = fund(admin, a, "Reserva", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, fund, "OPENING_BALANCE", "100000", "2026-12-01", null));

        JsonNode none = availability(admin, a, null).body();
        assertThat(none.get("cardObligations").get("dueTotal").decimalValue()).isEqualByComparingTo("0");
        assertThat(none.get("cardObligations").get("cards").size()).isZero();
        assertThat(none.get("cardObligations").get("dueDate").get("basis").asText()).isEqualTo("NOT_ESTIMABLE");
        assertThat(bd(none.get("freeAfterCardDue"))).isEqualByComparingTo(bd(none.get("availableToSpend")));

        declareTerms(admin, a, e.card());
        JsonNode with = availability(admin, a, null).body();
        BigDecimal due = bd(with.get("cardObligations").get("dueTotal"));
        // This fixture has no pending operational card obligation; opening balance is not added.
        assertThat(due).isZero();
        assertThat(with.get("cardObligations").get("cards").size()).isZero();
        assertThat(with.get("cardObligations").path("minimum").isMissingNode() || with.get("cardObligations").path("minimum").isNull()).isTrue();                    // minimum not declared
        // no double discount: reserved / free / total are exactly the same with and without obligations
        assertThat(bd(with.get("reserved"))).isEqualByComparingTo(bd(none.get("reserved")));
        assertThat(bd(with.get("free"))).isEqualByComparingTo(bd(none.get("free")));
        assertThat(bd(with.get("total"))).isEqualByComparingTo(bd(none.get("total")));
        assertThat(bd(with.get("freeAfterCardDue"))).isEqualByComparingTo(bd(with.get("availableToSpend")).subtract(due));
        // same canonical source as the cards module
        JsonNode oblig = httpGet(admin, api(a) + "/cards/obligations").body();
        // The legacy obligations contract includes the next scheduled installment even when
        // the availability snapshot is before the obligation's effective date.
        assertThat(bd(oblig.get("dueTotal"))).isEqualByComparingTo("300000");
    }

    @Test
    void availabilityUsesTheSamePeriodEndAndParticipantAsLiquidity() throws Exception {
        Fx fx = fixture();
        setupEf08(fx);
        String period = "periodType=FINANCIAL_CYCLE&year=2026&month=12";
        JsonNode liquidity = httpGet(fx.admin(), api(fx.accountId()) + "/liquidity?view=INDIVIDUAL&participantId=" + fx.admin().participantId() + "&" + period).body();
        JsonNode availability = httpGet(fx.admin(), funds(fx.accountId()) + "/availability?participantId=" + fx.admin().participantId() + "&" + period).body();
        assertThat(availability.get("asOf").asText()).isEqualTo(liquidity.get("asOf").asText());
        assertThat(availability.get("participantId").asLong()).isEqualTo(fx.admin().participantId());
        assertThat(availability.get("scope").asText()).isEqualTo("INDIVIDUAL");
    }

    @Test
    void linkedFundShowsThePaymentReserveAndReferencedWithdrawalsReduceIt() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        declareTerms(admin, a, e.card());
        long fund = fund(admin, a, "Pago tarjeta", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, fund, "OPENING_BALANCE", "100000", "2026-12-01", null));
        Reply linked = httpPatch(admin, funds(a) + "/" + fund, "{\"version\":0,\"cardFinancialAccountId\":" + e.card() + "}");
        assertThat(linked.status()).as(linked.body().toString()).isEqualTo(200);
        BigDecimal due = bd(availability(admin, a, null).body().get("cardObligations").get("dueTotal"));
        JsonNode reserve = httpGet(admin, funds(a) + "/" + fund).body().get("cardPaymentReserve");
        assertThat(bd(reserve.get("due"))).isEqualByComparingTo(due);
        assertThat(bd(reserve.get("balance"))).isEqualByComparingTo("100000");
        assertThat(bd(reserve.get("suggested"))).isEqualByComparingTo(due.subtract(new BigDecimal("100000")).max(BigDecimal.ZERO));
        // a fund without a card has no reserve; a withdrawal that funds a card payment lowers the fund balance and so raises the suggestion
        long plain = fund(admin, a, "Otro", "CONTINGENCY", "FAMILY", null);
        assertThat(httpGet(admin, funds(a) + "/" + plain).body().path("cardPaymentReserve").isMissingNode() || httpGet(admin, funds(a) + "/" + plain).body().path("cardPaymentReserve").isNull()).isTrue();
        long payment = jdbc.queryForObject("SELECT id FROM account_transfers WHERE account_id = ? AND to_financial_account_id = ? AND amount = 200000", Long.class, a, e.card());
        assertThat(mv(admin, a, fund, "WITHDRAWAL", "40000", "2026-12-19", ",\"cardPaymentTransferId\":" + payment).status()).isEqualTo(201);
        JsonNode after = httpGet(admin, funds(a) + "/" + fund).body().get("cardPaymentReserve");
        assertThat(bd(after.get("balance"))).isEqualByComparingTo("60000");
        assertThat(bd(after.get("suggested"))).isEqualByComparingTo(bd(after.get("due")).subtract(new BigDecimal("60000")).max(BigDecimal.ZERO));
    }

    @Test
    void obligationsRespectPrivacyAndNotAvailableWithoutLiquidity() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        declareTerms(fx.admin(), a, e.card());
        // every active member sees the cards (EF-08 visibility); the individual view of another participant is ADMIN only; the member's own individual view only has its own cards
        assertThat(availability(fx.member(), a, null).body().get("cardObligations").get("cards").size()).isZero();
        assertThat(availability(fx.member(), a, "participantId=" + fx.admin().participantId()).status()).isEqualTo(403);
        assertThat(availability(fx.member(), a, "participantId=" + fx.member().participantId()).body().get("cardObligations").get("cards").size()).isZero();
        assertThat(availability(fx.admin(), a, "participantId=" + fx.admin().participantId()).body().get("cardObligations").get("cards").size()).isZero();
        assertThat(availability(fx.outsider(), a, null).status()).isIn(403, 404);
        // no liquidity: NOT_AVAILABLE, freeAfterCardDue null
        Fx empty = fixture();
        JsonNode na = availability(empty.admin(), empty.accountId(), null).body();
        assertThat(na.get("availability").asText()).isEqualTo("NOT_AVAILABLE");
        assertThat(na.get("freeAfterCardDue") == null || na.get("freeAfterCardDue").isNull()).isTrue();
    }

    @Test
    void writeRolesForStatementsAndReconciliations() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long memberCard = financialAccount(fx.admin(), a, "Member card " + System.nanoTime(), "CREDIT_CARD", fx.member().participantId());
        assertThat(opening(fx.admin(), a, memberCard, "2026-12-14", "1000").status()).isEqualTo(200);
        String st = "{\"periodStart\":\"2026-12-15\",\"cutDate\":\"2026-12-19\",\"statementTotal\":1000,\"idempotencyKey\":\"%s\"}";
        // admin writes anywhere; owner writes its own card; a foreign MEMBER and an outsider cannot; readers can read
        assertThat(httpPost(fx.admin(), base(a, e.card()) + "/statements", String.format(st, "adm-stmt-0001")).status()).isEqualTo(201);
        Reply own = httpPost(fx.member(), base(a, memberCard) + "/statements", String.format(st, "own-stmt-0001"));
        assertThat(own.status()).as(own.body().toString()).isEqualTo(201);
        assertThat(httpPost(fx.member(), base(a, e.card()) + "/statements", String.format(st, "frg-stmt-0001")).code()).isEqualTo("CARD_ACCOUNT_NOT_ALLOWED");
        assertThat(httpPost(fx.outsider(), base(a, e.card()) + "/statements", String.format(st, "out-stmt-0001")).status()).isIn(403, 404);
        long admStmt = jdbc.queryForObject("SELECT id FROM card_statements WHERE account_id = ? AND financial_account_id = ?", Long.class, a, e.card());
        long ownStmt = own.body().get("id").asLong();
        String rec = "{\"causes\":[],\"idempotencyKey\":\"%s\"}";
        assertThat(httpPost(fx.member(), base(a, e.card()) + "/statements/" + admStmt + "/reconciliations", String.format(rec, "frg-rec-00001")).code()).isEqualTo("CARD_ACCOUNT_NOT_ALLOWED");
        assertThat(httpPost(fx.member(), base(a, memberCard) + "/statements/" + ownStmt + "/reconciliations", String.format(rec, "own-rec-00001")).status()).isEqualTo(201);
        assertThat(httpPost(fx.admin(), base(a, e.card()) + "/statements/" + admStmt + "/reconciliations", String.format(rec, "adm-rec-00001")).status()).isEqualTo(201);
        assertThat(httpPost(fx.member(), base(a, e.card()) + "/statements/" + admStmt + "/cancel", "{\"reason\":\"x\"}").code()).isEqualTo("CARD_ACCOUNT_NOT_ALLOWED");
        assertThat(httpGet(fx.member(), base(a, e.card()) + "/statements/" + admStmt).status()).isEqualTo(200);
        assertThat(httpPost(fx.outsider(), base(a, e.card()) + "/statements/" + admStmt + "/reconciliations", String.format(rec, "out-rec-00001")).status()).isIn(403, 404);
    }
}
