package com.easyfinance.liquidity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * EF-09 final adjustments, real JWT: (1) the EF-08 rule "a MEMBER only moves financial accounts it owns" extended to loans received, debt payments and receivable
 * cash movements (OWNER/ADMIN unrestricted; no linked account or no cash effect never blocked; rejections write nothing and audit nothing); (2) D2 numeric
 * reconciliation Liquidity vs financial position; (3) D5 replay/cashReference; (4) D6 RETROSPECTIVE_CYCLE without cycleStartDay.
 */
class FinancialAccountOwnershipIT extends LiquidityITSupport {

    private static final String DEBT_CODE = "DEBT_FINANCIAL_ACCOUNT_NOT_ALLOWED";
    private static final String RECEIVABLE_CODE = "RECEIVABLE_FINANCIAL_ACCOUNT_NOT_ALLOWED";

    private int seq;

    private String key() {
        return "key-own-" + (++seq) + "-" + System.nanoTime();
    }

    private long interestOnly(long a, long p, String name) {
        long debt = jdbc.queryForObject("INSERT INTO debts (account_id, participant_id, source_type, name, total_amount, remaining_amount, scheduled_total_amount, start_date, state, repayment_mode, periodic_interest_rate, interest_period) "
                + "VALUES (?,?,'MANUAL',?,100,100,100,?,'ACTIVE','INTEREST_ONLY',0.02,'MONTHLY') RETURNING id", Long.class, a, p, name, d("2026-01-01"));
        jdbc.update("INSERT INTO debt_capital_movements (account_id, debt_id, movement_type, amount, movement_date, date_precision, cash_effect, status) VALUES (?,?,'INITIAL_PRINCIPAL',100,NULL,'UNKNOWN','NONE','ACTIVE')", a, debt);
        return debt;
    }

    private String loan(Long method, Long participant) {
        return "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":500,\"movementDate\":\"2026-12-17\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"CASH_INFLOW\""
                + (method == null ? "" : ",\"paymentMethodId\":" + method) + (participant == null ? "" : ",\"participantId\":" + participant) + ",\"idempotencyKey\":\"" + key() + "\"}";
    }

    private Reply delete(Actor who, String url) throws Exception {
        return read(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(url).header("Authorization", who.bearer())).andReturn().getResponse());
    }

    private Reply postEmpty(Actor who, String url) throws Exception {
        return read(mvc.perform(post(url).header("Authorization", who.bearer()).contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse());
    }

    private record Scene(Fx fx, Ef08 e, long a, long p1, long p2, long pmMine, long mineAccount) {
        long foreign() {
            return e.legacy().pmDebit();   // -> bank, owner p1 (the admin)
        }

        long noOwner() {
            return e.legacy().pmCash();    // -> household cash, no owner
        }

        long unlinked() {
            return e.legacy().pmWallet();  // no financial account
        }
    }

    private Scene scene() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        long p2 = fx.member().participantId();
        long mine = financialAccount(fx.admin(), a, "Mine " + System.nanoTime(), "BANK_ACCOUNT", p2);
        assertThat(opening(fx.admin(), a, mine, "2026-12-14", "100000").status()).isEqualTo(200);
        long pmMine = method(a, "DEBIT_CARD");
        assertThat(link(fx.admin(), a, pmMine, mine, "2026-12-15").status()).isEqualTo(200);
        return new Scene(fx, e, a, fx.admin().participantId(), p2, pmMine, mine);
    }

    private int movementRows(long debt) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Integer.class, debt);
    }

    @Test
    void loanReceivedMatrixOwnerMemberOwnForeignUnlinked() throws Exception {
        Scene s = scene();
        long debt = interestOnly(s.a(), s.p1(), "Prestamo matriz");
        String url = api(s.a()) + "/debts/" + debt + "/capital-movements";
        Actor m = s.fx().member();
        Actor admin = s.fx().admin();
        int rows = movementRows(debt);
        int audits = auditTotal(s.a());
        var total = jdbc.queryForObject("SELECT total_amount FROM debts WHERE id = ?", java.math.BigDecimal.class, debt);

        // MEMBER x foreign account / account without owner: 403, nothing written, nothing audited
        Reply foreign = httpPost(m, url, loan(s.foreign(), s.p2()));
        assertThat(foreign.status()).isEqualTo(403);
        assertThat(foreign.code()).isEqualTo(DEBT_CODE);
        assertThat(httpPost(m, url, loan(s.noOwner(), s.p2())).code()).isEqualTo(DEBT_CODE);
        assertThat(movementRows(debt)).isEqualTo(rows);
        assertThat(auditTotal(s.a())).isEqualTo(audits);
        assertThat(jdbc.queryForObject("SELECT total_amount FROM debts WHERE id = ?", java.math.BigDecimal.class, debt)).isEqualByComparingTo(total);

        // MEMBER x own account / unlinked method / no cash effect: allowed
        var before = balanceOf(admin, s.a(), s.mineAccount(), null);
        assertThat(httpPost(m, url, loan(s.pmMine(), s.p2())).status()).isEqualTo(201);
        assertThat(balanceOf(admin, s.a(), s.mineAccount(), null)).isEqualByComparingTo(before.add(bd("500")));
        Reply unlinked = httpPost(m, url, loan(s.unlinked(), s.p2()));
        assertThat(unlinked.status()).as(unlinked.body().toString()).isEqualTo(201);   // D7: accepted, stays UNASSIGNED
        assertThat(httpPost(m, url, "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":10,\"cashEffect\":\"NONE\",\"idempotencyKey\":\"" + key() + "\"}").status()).isEqualTo(201);

        // ADMIN x any account
        Reply adminForeign = httpPost(admin, url, loan(s.foreign(), s.p1()));
        assertThat(adminForeign.status()).isEqualTo(201);
        long foreignMovement = adminForeign.body().get("movement").get("id").asLong();
        Reply adminNoOwner = httpPost(admin, url, loan(s.noOwner(), s.p1()));
        assertThat(adminNoOwner.status()).isEqualTo(201);

        // cancel: MEMBER cannot cancel a movement that entered a foreign account; atomic
        int auditsBeforeCancel = auditTotal(s.a());
        Reply denied = httpPost(m, url + "/" + foreignMovement + "/cancel", "{}");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.code()).isEqualTo(DEBT_CODE);
        assertThat(jdbc.queryForObject("SELECT status FROM debt_capital_movements WHERE id = ?", String.class, foreignMovement)).isEqualTo("ACTIVE");
        assertThat(auditTotal(s.a())).isEqualTo(auditsBeforeCancel);
        // ... and a member cancels the one that entered its own account; the admin cancels the foreign one
        long ownMovement = jdbc.queryForObject("SELECT id FROM debt_capital_movements WHERE debt_id = ? AND payment_method_id = ? AND status = 'ACTIVE'", Long.class, debt, s.pmMine());
        assertThat(postEmpty(m, url + "/" + ownMovement + "/cancel").status()).isEqualTo(204);
        assertThat(postEmpty(admin, url + "/" + foreignMovement + "/cancel").status()).isEqualTo(204);
        assertThat(balanceOf(admin, s.a(), s.mineAccount(), null)).isEqualByComparingTo(before);
    }

    @Test
    void debtPaymentMatrixCreateUpdateCancelAndReclassify() throws Exception {
        Scene s = scene();
        long debt = debt(s.a(), s.p1(), "MANUAL", null, "Deuda pagos", 1_000_000, "ACTIVE");
        String url = api(s.a()) + "/debts/" + debt + "/payments";
        Actor m = s.fx().member();
        Actor admin = s.fx().admin();
        String payment = "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":100000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\",\"createExpense\":false,\"paymentMethodId\":";
        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE debt_id = ?", Integer.class, debt);
        int audits = auditTotal(s.a());
        var remaining = jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", java.math.BigDecimal.class, debt);

        Reply foreign = httpPost(m, url, payment + s.foreign() + "}");
        assertThat(foreign.status()).isEqualTo(403);
        assertThat(foreign.code()).isEqualTo(DEBT_CODE);
        assertThat(httpPost(m, url, payment + s.noOwner() + "}").code()).isEqualTo(DEBT_CODE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_payments WHERE debt_id = ?", Integer.class, debt)).isEqualTo(rows);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM debts WHERE id = ?", java.math.BigDecimal.class, debt)).isEqualByComparingTo(remaining);
        assertThat(auditTotal(s.a())).isEqualTo(audits);

        // allowed: own account, unlinked method, no method (legacy), withheld legacy path
        long own = httpPost(m, url, payment + s.pmMine() + "}").body().get("payment").get("id").asLong();
        assertThat(httpPost(m, url, payment + s.unlinked() + "}").status()).isEqualTo(201);
        assertThat(httpPost(m, url, "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":1000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\"}").status()).isEqualTo(201);
        assertThat(httpPost(m, url, "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":1000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\",\"cashflowTreatment\":\"ALREADY_WITHHELD\"}").status()).isEqualTo(201);
        // admin pays from a foreign account
        Reply adminPay = httpPost(admin, url, payment + s.foreign() + "}");
        assertThat(adminPay.status()).isEqualTo(201);
        long foreignPayment = adminPay.body().get("payment").get("id").asLong();

        // MEMBER cannot modify, reclassify or cancel the payment of a foreign account; nothing changes
        int auditsNow = auditTotal(s.a());
        String update = "{\"paymentType\":\"CAPITAL_PAYMENT\",\"capitalAmount\":50000,\"interestAmount\":0,\"paymentDate\":\"2026-12-19\"}";
        Reply put = httpPut(m, url + "/" + foreignPayment, update);
        assertThat(put.status()).isEqualTo(403);
        assertThat(put.code()).isEqualTo(DEBT_CODE);
        assertThat(httpPatch(m, url + "/" + foreignPayment + "/cashflow-treatment", "{\"cashflowTreatment\":\"ALREADY_WITHHELD\",\"reason\":\"reclasificacion de prueba\"}").code()).isEqualTo(DEBT_CODE);
        Reply del = delete(m, url + "/" + foreignPayment);
        assertThat(del.status()).isEqualTo(403);
        assertThat(del.code()).isEqualTo(DEBT_CODE);
        assertThat(jdbc.queryForObject("SELECT capital_amount FROM debt_payments WHERE id = ?", java.math.BigDecimal.class, foreignPayment)).isEqualByComparingTo("100000");
        assertThat(jdbc.queryForObject("SELECT status FROM debt_payments WHERE id = ?", String.class, foreignPayment)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT cashflow_treatment FROM debt_payments WHERE id = ?", String.class, foreignPayment)).isEqualTo("CASH_OUTFLOW");
        assertThat(auditTotal(s.a())).isEqualTo(auditsNow);

        // own payments are fully manageable by the member; the admin manages the foreign one
        assertThat(httpPut(m, url + "/" + own, update).status()).isEqualTo(200);
        assertThat(delete(m, url + "/" + own).status()).isEqualTo(204);
        assertThat(httpPut(admin, url + "/" + foreignPayment, update).status()).isEqualTo(200);
        assertThat(delete(admin, url + "/" + foreignPayment).status()).isEqualTo(204);
    }

    @Test
    void receivableCashMovementsMatrix() throws Exception {
        Scene s = scene();
        Actor m = s.fx().member();
        Actor admin = s.fx().admin();
        String base = api(s.a());
        Reply cp = httpPost(admin, base + "/counterparties", "{\"idempotencyKey\":\"" + key() + "\",\"name\":\"Tercero " + System.nanoTime() + "\",\"relationship\":\"FAMILY\"}");
        assertThat(cp.status()).as(cp.body().toString()).isEqualTo(201);
        long counterparty = cp.body().get("counterparty").get("id").asLong();
        Reply rec = httpPost(admin, base + "/receivables", "{\"idempotencyKey\":\"" + key() + "\",\"counterpartyId\":" + counterparty + ",\"ownerParticipantId\":" + s.p1() + ",\"name\":\"Prestamo a tercero\","
                + "\"originatedPrecision\":\"UNKNOWN\",\"origin\":{\"type\":\"OPENING_BALANCE\",\"capitalAmount\":1000000,\"datePrecision\":\"UNKNOWN\"}}");
        assertThat(rec.status()).as(rec.body().toString()).isEqualTo(201);
        long r = rec.body().get("receivable").get("id").asLong();
        String url = base + "/receivables/" + r + "/movements";

        int rows = jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE receivable_id = ?", Integer.class, r);
        int audits = auditTotal(s.a());
        Reply foreign = httpPost(m, url, move("DISBURSEMENT", "CASH_OUTFLOW", s.foreign(), s.p2()));
        assertThat(foreign.status()).as(foreign.body().toString()).isEqualTo(403);
        assertThat(foreign.code()).isEqualTo(RECEIVABLE_CODE);
        assertThat(httpPost(m, url, move("COLLECTION", "CASH_INFLOW", s.noOwner(), s.p2())).code()).isEqualTo(RECEIVABLE_CODE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receivable_movements WHERE receivable_id = ?", Integer.class, r)).isEqualTo(rows);
        assertThat(auditTotal(s.a())).isEqualTo(audits);

        // allowed for the member: own account, unlinked method, no cash effect
        Reply own = httpPost(m, url, move("DISBURSEMENT", "CASH_OUTFLOW", s.pmMine(), s.p2()));
        assertThat(own.status()).as(own.body().toString()).isEqualTo(201);
        long ownMovement = own.body().get("movement").get("id").asLong();
        assertThat(httpPost(m, url, move("DISBURSEMENT", "CASH_OUTFLOW", s.unlinked(), s.p2())).status()).isEqualTo(201);
        assertThat(httpPost(m, url, "{\"idempotencyKey\":\"" + key() + "\",\"movement\":{\"type\":\"DISBURSEMENT\",\"capitalAmount\":10,\"date\":\"2026-12-18\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"NONE\",\"cashNoneReason\":\"HISTORICAL_PRE_REGISTRATION\"}}").status()).isEqualTo(201);
        // admin: any account
        Reply adminForeign = httpPost(admin, url, move("COLLECTION", "CASH_INFLOW", s.foreign(), s.p1()));
        assertThat(adminForeign.status()).as(adminForeign.body().toString()).isEqualTo(201);
        long foreignMovement = adminForeign.body().get("movement").get("id").asLong();

        // cancel / replace of a movement that touched a foreign account are denied and atomic
        int auditsNow = auditTotal(s.a());
        Reply cancel = httpPost(m, url + "/" + foreignMovement + "/cancel", "{\"idempotencyKey\":\"" + key() + "\",\"reason\":\"prueba de permisos\"}");
        assertThat(cancel.status()).isEqualTo(403);
        assertThat(cancel.code()).isEqualTo(RECEIVABLE_CODE);
        Reply replace = httpPost(m, url + "/" + foreignMovement + "/replace", "{\"idempotencyKey\":\"" + key() + "\",\"reason\":\"prueba de permisos\",\"movement\":" + body("COLLECTION", "CASH_INFLOW", s.pmMine(), s.p2()) + "}");
        assertThat(replace.code()).isEqualTo(RECEIVABLE_CODE);
        // replacing an own movement by a movement into a foreign account is denied too
        Reply toForeign = httpPost(m, url + "/" + ownMovement + "/replace", "{\"idempotencyKey\":\"" + key() + "\",\"reason\":\"prueba de permisos\",\"movement\":" + body("DISBURSEMENT", "CASH_OUTFLOW", s.foreign(), s.p2()) + "}");
        assertThat(toForeign.code()).isEqualTo(RECEIVABLE_CODE);
        assertThat(jdbc.queryForObject("SELECT status FROM receivable_movements WHERE id = ?", String.class, foreignMovement)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT status FROM receivable_movements WHERE id = ?", String.class, ownMovement)).isEqualTo("ACTIVE");
        assertThat(auditTotal(s.a())).isEqualTo(auditsNow);
        // member cancels its own; admin cancels the foreign one
        assertThat(httpPost(m, url + "/" + ownMovement + "/cancel", "{\"idempotencyKey\":\"" + key() + "\",\"reason\":\"anulacion propia\"}").status()).isEqualTo(200);
        assertThat(httpPost(admin, url + "/" + foreignMovement + "/cancel", "{\"idempotencyKey\":\"" + key() + "\",\"reason\":\"anulacion admin\"}").status()).isEqualTo(200);
    }

    private String body(String type, String effect, long method, long participant) {
        return "{\"type\":\"" + type + "\",\"capitalAmount\":100,\"interestAmount\":0,\"date\":\"2026-12-18\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"" + effect + "\",\"paymentMethodId\":" + method + ",\"participantId\":" + participant + "}";
    }

    private String move(String type, String effect, long method, long participant) {
        return "{\"idempotencyKey\":\"" + key() + "\",\"movement\":" + body(type, effect, method, participant) + "}";
    }

    // ------------------------------------------------------------------------------------------------ D2

    @Test
    void liquidityAndFinancialPositionReconcileNumerically() throws Exception {
        Scene s = scene();
        Actor admin = s.fx().admin();
        Reply liq = liquidity(admin, s.a(), "asOf=2026-12-20");
        Reply pos = httpGet(admin, api(s.a()) + "/analytics/financial-position?asOf=2026-12-20");
        assertThat(liq.status()).isEqualTo(200);
        assertThat(pos.status()).isEqualTo(200);
        // the EF-08 "financialNetPosition" is only liquidity - cards, now also published as liquidNetPosition
        assertThat(bd(liq.body().get("liquidNetPosition"))).isEqualByComparingTo(bd(liq.body().get("financialNetPosition")));
        assertThat(bd(liq.body().get("liquidNetPosition"))).isEqualByComparingTo(bd(liq.body().get("liquidTotal")).subtract(bd(liq.body().get("liabilityTotal"))));
        JsonNode rec = pos.body().get("reconciliationToLiquidity");
        JsonNode c = pos.body().get("components");
        // The reconciliation is patrimonial: installment capital is excluded from cardLiabilities
        // because it is already represented by debtsPrincipal. Cuentas Financieras intentionally
        // exposes the complete operational card debt in its own liquidNetPosition.
        assertThat(bd(rec.get("liquidNetPosition"))).isEqualByComparingTo(
                bd(rec.get("liquidity")).subtract(bd(rec.get("cardLiabilities"))));
        assertThat(bd(rec.get("liquidity"))).isEqualByComparingTo(bd(liq.body().get("liquidTotal")));
        assertThat(bd(rec.get("cardLiabilities"))).isEqualByComparingTo(bd(c.get("cardLiabilities")));
        // liquidity - cards + receivables - debts = financial net position (and it differs from the liquidity figure because debts exist)
        var expected = bd(rec.get("liquidNetPosition")).add(bd(c.get("receivablesPrincipal"))).subtract(bd(c.get("debtsPrincipal")));
        assertThat(bd(pos.body().get("financialNetPosition"))).isEqualByComparingTo(expected);
        assertThat(bd(rec.get("financialNetPosition"))).isEqualByComparingTo(expected);
        assertThat(bd(c.get("debtsPrincipal")).signum()).isPositive();
        assertThat(bd(pos.body().get("financialNetPosition"))).isNotEqualByComparingTo(bd(liq.body().get("financialNetPosition")));
    }

    // ------------------------------------------------------------------------------------------------ D5

    @Test
    void capitalMovementReplayExposesReplayedAndTheSameCashReference() throws Exception {
        today("2026-12-20");
        Fx fx = fixture();
        long a = fx.accountId();
        long p1 = fx.admin().participantId();
        long cat = category(a, "INCOME");
        long income = incomeRow(a, cat, p1, 500, "2026-12-10", "ACTIVE");
        long debt = interestOnly(a, p1, "Referencia");
        String url = api(a) + "/debts/" + debt + "/capital-movements";
        String key = key();
        String body = "{\"movementType\":\"ADDITIONAL_DISBURSEMENT\",\"amount\":500,\"movementDate\":\"2026-12-10\",\"datePrecision\":\"EXACT\",\"cashEffect\":\"NONE\",\"cashNoneReason\":\"ALREADY_RECORDED_ELSEWHERE\","
                + "\"cashReference\":{\"kind\":\"EF_INCOME\",\"id\":" + income + "},\"idempotencyKey\":\"" + key + "\"}";
        Reply created = httpPost(fx.admin(), url, body);
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        assertThat(created.body().get("replayed").asBoolean()).isFalse();
        Reply replay = httpPost(fx.admin(), url, body);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        for (JsonNode movement : new JsonNode[]{created.body().get("movement"), replay.body().get("movement")}) {
            assertThat(movement.get("cashReference").get("kind").asText()).isEqualTo("EF_INCOME");
            assertThat(movement.get("cashReference").get("id").asLong()).isEqualTo(income);
            assertThat(movement.has("cashReferenceIncomeId")).isFalse();
        }
        Reply list = httpGet(fx.admin(), url);
        JsonNode referenced = null;
        for (JsonNode n : list.body()) {
            if (n.get("id").asLong() == created.body().get("movement").get("id").asLong()) {
                referenced = n;
            }
        }
        assertThat(referenced).isNotNull();
        assertThat(referenced.get("cashReference").get("id").asLong()).isEqualTo(income);
        assertThat(referenced.get("cashReference").get("kind").asText()).isEqualTo("EF_INCOME");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ?", Integer.class, debt)).isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------------ D6

    @Test
    void retrospectiveCycleWithoutStartDayIsRejectedWithEveryGroupBy() throws Exception {
        Fx fx = fixture();
        String base = api(fx.accountId()) + "/analytics/financial-flows?from=2026-11-01&to=2026-12-20&periodType=RETROSPECTIVE_CYCLE";
        for (String groupBy : new String[]{"TOTAL", "PERIOD", ""}) {
            Reply r = httpGet(fx.admin(), base + (groupBy.isEmpty() ? "" : "&groupBy=" + groupBy));
            assertThat(r.status()).as(groupBy).isEqualTo(422);
            assertThat(r.code()).isEqualTo("PERIOD_CYCLE_START_DAY_REQUIRED");
        }
        assertThat(httpGet(fx.admin(), base + "&groupBy=PERIOD&cycleStartDay=15").status()).isEqualTo(200);
        assertThat(httpGet(fx.admin(), api(fx.accountId()) + "/analytics/financial-flows?from=2026-11-01&to=2026-12-20&groupBy=TOTAL").status()).isEqualTo(200);
    }
}
