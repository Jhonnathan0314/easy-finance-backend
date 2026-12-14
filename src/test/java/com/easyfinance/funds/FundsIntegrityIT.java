package com.easyfinance.funds;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-10 integrity on one thread: chronological non-negative balance (also cancelling / replacing), idempotency, atomicity, audit, validations, state machine and the DB backstops. */
class FundsIntegrityIT extends FundsITSupport {

    @AfterEach
    void dropTriggers() {
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_ef10() CASCADE");
    }

    private void failAuditOf(long accountId, String eventType) {
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_audit_ef10() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'forced audit failure'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER trg_fail_audit_ef10_" + accountId + "_" + eventType.toLowerCase() + " BEFORE INSERT ON audit_events FOR EACH ROW WHEN (NEW.account_id = " + accountId
                + " AND NEW.event_type = '" + eventType + "') EXECUTE FUNCTION fail_audit_ef10()");
    }

    // ------------------------------------------------------------------------------------------------ chronological balance
    @Test
    void theBalanceIsNeverNegativeAtAnyDateAlsoWhenCancellingOrReplacing() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Cronologia", "CONTINGENCY", "FAMILY", null);
        long c1 = ok(mv(admin, a, f, "CONTRIBUTION", "300", "2026-12-01", null));
        long c2 = ok(mv(admin, a, f, "CONTRIBUTION", "100", "2026-12-10", null));
        long w = ok(mv(admin, a, f, "WITHDRAWAL", "350", "2026-12-15", null));
        assertThat(dbBalance(f)).isEqualByComparingTo("50");

        // a withdrawal dated BEFORE the contributions cannot fit even if the final balance would be positive
        Reply early = mv(admin, a, f, "WITHDRAWAL", "10", "2026-11-30", null);
        assertThat(early.status()).isEqualTo(422);
        assertThat(early.code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(early.body().get("details").toString()).contains("firstNegativeDate").contains("2026-11-30").contains("resultingBalance").contains("-10");
        // overdrawing the final balance too
        assertThat(mv(admin, a, f, "WITHDRAWAL", "51", "2026-12-16", null).code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(ok(mv(admin, a, f, "UTILIZATION", "50", "2026-12-16", null))).isPositive();

        // cancelling the first contribution would leave the balance negative on 2026-12-10 (100 - 0) ... and on 12-15: rejected, nothing written
        long auditBefore = auditTotal(a);
        long movementsBefore = rows("fund_movements", a);
        Reply cancelC1 = cancel(admin, a, f, c1, "error");
        assertThat(cancelC1.status()).isEqualTo(422);
        assertThat(cancelC1.code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(rows("fund_movements", a)).isEqualTo(movementsBefore);
        assertThat(auditTotal(a)).isEqualTo(auditBefore);
        assertThat(jdbc.queryForObject("SELECT status FROM fund_movements WHERE id = ?", String.class, c1)).isEqualTo("ACTIVE");
        // cancelling a withdrawal is always fine and frees the balance; then the contribution can go only if the rest allows
        assertThat(cancel(admin, a, f, w, "no aplica").status()).isEqualTo(200);
        assertThat(dbBalance(f)).isEqualByComparingTo("350");
        // replacing the 300 contribution by 40 leaves 100 + 40 - 50 = 90 fine on the final date but 12-01: 40 >= 0 ok; replacing the 100 by 40 (12-10: 340) fine
        Reply replaced = replace(admin, a, f, c1, "CONTRIBUTION", "40", "2026-12-01", null);
        assertThat(replaced.status()).as(replaced.body().toString()).isEqualTo(201);
        assertThat(replaced.body().get("movement").get("replacesMovementId").asLong()).isEqualTo(c1);
        assertThat(jdbc.queryForObject("SELECT status FROM fund_movements WHERE id = ?", String.class, c1)).isEqualTo("CANCELLED");
        assertThat(dbBalance(f)).isEqualByComparingTo("90");                                // 40 + 100 - 50
        // a replacement that would break the sequence is refused and leaves the original ACTIVE
        long newC = replaced.body().get("movement").get("id").asLong();
        long again = rows("fund_movements", a);
        Reply bad = replace(admin, a, f, c2, "CONTRIBUTION", "5", "2026-12-10", null);       // 40 + 5 - 50 = -5 on 2026-12-16
        assertThat(bad.code()).isEqualTo("FUND_BALANCE_INSUFFICIENT");
        assertThat(bad.body().get("details").toString()).contains("2026-12-16").contains("-5");
        assertThat(rows("fund_movements", a)).isEqualTo(again);
        assertThat(jdbc.queryForObject("SELECT status FROM fund_movements WHERE id = ?", String.class, c2)).isEqualTo("ACTIVE");
        assertThat(newC).isPositive();
    }

    @Test
    void openingBalanceIsUniqueAndDeclared() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Apertura", "CONTINGENCY", "FAMILY", null);
        long o = ok(mv(fx.admin(), a, f, "OPENING_BALANCE", "500", "2026-12-01", null));
        assertThat(mv(fx.admin(), a, f, "OPENING_BALANCE", "1", "2026-12-02", null).code()).isEqualTo("FUND_OPENING_EXISTS");
        assertThat(replace(fx.admin(), a, f, o, "OPENING_BALANCE", "700", "2026-12-01", null).status()).isEqualTo(201);
        assertThat(dbBalance(f)).isEqualByComparingTo("700");
        assertThat(httpGet(fx.admin(), funds(a) + "/" + f).body().get("declaredOpeningBalance").decimalValue()).isEqualByComparingTo("700");
    }

    // ------------------------------------------------------------------------------------------------ validations, rejections do not write or audit
    @Test
    void rejectionsNeverWriteNorAudit() throws Exception {
        Fx fx = fixture();
        Ef08 e = setupEf08(fx);
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Rechazos", "CONTINGENCY", "FAMILY", null);
        long plain = fund(admin, a, "SinCuenta", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, f, "OPENING_BALANCE", "1000", "2026-12-01", null));
        long movements = rows("fund_movements", a);
        long audits = auditTotal(a);
        long fundsBefore = rows("funds", a);
        assertThat(mv(admin, a, f, "CONTRIBUTION", "10", "2026-12-21", null).code()).isEqualTo("FUND_MOVEMENT_DATE_INVALID");           // future (today 12-20)
        assertThat(mv(admin, a, f, "CONTRIBUTION", "0", "2026-12-01", null).code()).isEqualTo("FUND_MOVEMENT_AMOUNT_INVALID");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "1.234", "2026-12-01", null).code()).isEqualTo("FUND_MOVEMENT_AMOUNT_INVALID");
        assertThat(mv(admin, a, f, "WITHDRAWAL", "10", "2026-12-01", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":1").code()).isEqualTo("FUND_MOVEMENT_INVALID");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "10", "2026-12-01", ",\"expenseId\":1").code()).isEqualTo("FUND_MOVEMENT_INVALID");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "10", "2026-12-01", ",\"transferId\":1").code()).isEqualTo("FUND_MOVEMENT_INVALID");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "10", "2026-12-01", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":1").code()).isEqualTo("FUND_HELD_ACCOUNT_REQUIRED");
        assertThat(mvKey(admin, a, f, "CONTRIBUTION", "10", "2026-12-01", "short", null).code()).isEqualTo("IDEMPOTENCY_KEY_INVALID");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "10", "2026-12-01", ",\"participantId\":999999999").code()).isEqualTo("FUND_PARTICIPANT_INVALID");
        assertThat(mv(admin, a, f, "UTILIZATION", "10", "2026-12-01", ",\"expenseId\":999999999").code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
        // a cancelled expense / a transfer INTO another account / a debt-payment expense cannot be referenced
        long cancelled = expense(a, e.legacy().expCat(), e.legacy().pmDebit(), admin.participantId(), 500, "2026-12-19", "PAID", "SIMPLE", "CANCELLED");
        assertThat(mv(admin, a, f, "UTILIZATION", "10", "2026-12-19", ",\"expenseId\":" + cancelled).code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
        long heldFund = fund(admin, a, "Cuenta", "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.cash());
        long toBank = transferOk(admin, a, e.cash(), e.bank(), "1000", "2026-12-19").body().get("id").asLong();
        assertThat(mv(admin, a, heldFund, "CONTRIBUTION", "10", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":" + toBank).code()).isEqualTo("FUND_TRANSFER_DESTINATION_MISMATCH");
        assertThat(mv(admin, a, heldFund, "CONTRIBUTION", "10", "2026-12-19", ",\"fundingMode\":\"TRANSFERRED\",\"transferId\":999999999").code()).isEqualTo("FUND_REFERENCE_RECORD_UNAVAILABLE");
        // fund target / ownership / dedicated account validations
        assertThat(newFund(admin, a, "Pasado " + System.nanoTime(), "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":10,\"targetDate\":\"2026-12-19\"").code()).isEqualTo("FUND_TARGET_INVALID");
        assertThat(newFund(admin, a, "Rec " + System.nanoTime(), "RECURRING", "FAMILY", ",\"targetDate\":\"2027-01-19\"").code()).isEqualTo("FUND_TARGET_INVALID");
        assertThat(newFund(admin, a, "Card " + System.nanoTime(), "CONTINGENCY", "FAMILY", ",\"heldFinancialAccountId\":" + e.card()).code()).isEqualTo("FUND_HELD_ACCOUNT_INVALID");
        assertThat(newFund(admin, a, "Own " + System.nanoTime(), "CONTINGENCY", "INDIVIDUAL", ",\"ownerParticipantId\":" + fx.member().participantId() + ",\"heldFinancialAccountId\":" + e.bank()).code())
                .isEqualTo("FUND_HELD_ACCOUNT_OWNER_MISMATCH");
        assertThat(newFund(admin, a, "Fam " + System.nanoTime(), "CONTINGENCY", "FAMILY", ",\"ownerParticipantId\":" + admin.participantId()).code()).isEqualTo("FUND_OWNER_INVALID");
        assertThat(rows("fund_movements", a)).isEqualTo(movements + 0);
        assertThat(rows("funds", a)).isEqualTo(fundsBefore + 1);         // only the held fund created by this test
        assertThat(auditTotal(a)).isEqualTo(audits + 2);       // FUND_CREATED of that fund + ACCOUNT_TRANSFER_CREATED, nothing for the rejections
        assertThat(plain).isPositive();
    }

    @Test
    void movementsOfInactiveFundsAndStateMachine() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Estados", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1000,\"targetDate\":\"2027-03-10\"");
        long c = ok(mv(admin, a, f, "CONTRIBUTION", "400", "2026-12-10", null));
        assertThat(httpPost(admin, funds(a) + "/" + f + "/close", "{\"reason\":\"fin\"}").code()).isEqualTo("FUND_CLOSE_REQUIRES_CONFIRMATION");      // balance 400: never released in silence
        Reply closed = httpPost(admin, funds(a) + "/" + f + "/close", "{\"reason\":\"fin\",\"confirmReleaseBalance\":true}");
        assertThat(closed.status()).isEqualTo(200);
        assertThat(closed.body().get("state").asText()).isEqualTo("CLOSED");
        assertThat(closed.body().get("replayed").asBoolean()).isFalse();
        assertThat(bd(closed.body().get("balance"))).isEqualByComparingTo("400");                      // closing keeps movements and balance
        assertThat(httpPost(admin, funds(a) + "/" + f + "/close", null == null ? "{}" : "").body().get("replayed").asBoolean()).isTrue();
        assertThat(mv(admin, a, f, "CONTRIBUTION", "1", "2026-12-11", null).code()).isEqualTo("FUND_NOT_ACTIVE");
        assertThat(cancel(admin, a, f, c, "x").code()).isEqualTo("FUND_NOT_ACTIVE");
        // a closed fund reserves nothing
        long other = fund(admin, a, "Otro", "CONTINGENCY", "FAMILY", null);
        ok(mv(admin, a, other, "CONTRIBUTION", "50", "2026-12-10", null));
        assertThat(bd(availability(admin, a, null).body().get("reserved"))).isEqualByComparingTo("50");
        Reply reopened = httpPost(admin, funds(a) + "/" + f + "/reopen", "{}");
        assertThat(reopened.body().get("state").asText()).isEqualTo("ACTIVE");
        assertThat(bd(reopened.body().get("balance"))).isEqualByComparingTo("400");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/archive", "{}").code()).isEqualTo("FUND_BALANCE_NOT_ZERO");
        ok(mv(admin, a, f, "WITHDRAWAL", "400", "2026-12-12", null));
        Reply archived = httpPost(admin, funds(a) + "/" + f + "/archive", "{}");
        assertThat(archived.body().get("state").asText()).isEqualTo("ARCHIVED");
        assertThat(httpPost(admin, funds(a) + "/" + f + "/reopen", "{}").code()).isEqualTo("FUND_NOT_ACTIVE");
        assertThat(httpPatch(admin, funds(a) + "/" + f, "{\"version\":" + archived.body().get("version").asLong() + ",\"name\":\"x\"}").code()).isEqualTo("FUND_NOT_ACTIVE");
        // names: unique among non archived funds, free again once archived
        Reply dup = newFund(admin, a, "Otro", "CONTINGENCY", "FAMILY", null);
        assertThat(dup.status()).isEqualTo(201);
        String name = httpGet(admin, funds(a) + "/" + other).body().get("name").asText();
        assertThat(httpPost(admin, funds(a), "{\"name\":\"" + name.toUpperCase() + "\",\"kind\":\"CONTINGENCY\",\"scope\":\"FAMILY\",\"idempotencyKey\":\"" + key() + "\"}").code()).isEqualTo("FUND_NAME_EXISTS");
    }

    @Test
    void optimisticVersionAndTargetAdjustmentHistory() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        long f = fund(admin, a, "Version", "FUTURE_EXPENSE", "FAMILY", ",\"targetAmount\":1000,\"targetDate\":\"2027-03-10\"");
        JsonNode v0 = httpGet(admin, funds(a) + "/" + f).body();
        long version = v0.get("version").asLong();
        Reply ok = httpPatch(admin, funds(a) + "/" + f, "{\"version\":" + version + ",\"targetAmount\":2000,\"notes\":\"n\"}");
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
        assertThat(ok.body().get("version").asLong()).isEqualTo(version + 1);
        assertThat(httpPatch(admin, funds(a) + "/" + f, "{\"version\":" + version + ",\"targetAmount\":3000}").code()).isEqualTo("FUND_VERSION_CONFLICT");
        assertThat(httpPatch(admin, funds(a) + "/" + f, "{\"name\":\"x\"}").code()).isEqualTo("FUND_VERSION_REQUIRED");
        // nothing to change: no write, no audit
        long audits = auditTotal(a);
        assertThat(httpPatch(admin, funds(a) + "/" + f, "{\"version\":" + (version + 1) + "}").body().get("version").asLong()).isEqualTo(version + 1);
        assertThat(auditTotal(a)).isEqualTo(audits);
        JsonNode history = httpGet(admin, funds(a) + "/" + f + "/target-history").body();
        assertThat(history.size()).isEqualTo(1);
        assertThat(history.get(0).get("changeType").asText()).isEqualTo("ADJUSTMENT");
        assertThat(bd(history.get(0).get("previousTarget").get("amount"))).isEqualByComparingTo("1000");
        assertThat(bd(history.get(0).get("newTarget").get("amount"))).isEqualByComparingTo("2000");
    }

    // ------------------------------------------------------------------------------------------------ idempotency, atomicity, audit
    @Test
    void idempotencyReplaysAndDifferentContentConflicts() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        String fundKey = key();
        String body = "{\"name\":\"Idem " + System.nanoTime() + "\",\"kind\":\"CONTINGENCY\",\"scope\":\"FAMILY\",\"targetAmount\":900,\"idempotencyKey\":\"" + fundKey + "\"}";
        Reply first = httpPost(admin, funds(a), body);
        assertThat(first.status()).isEqualTo(201);
        long audits = auditTotal(a);
        Reply replay = httpPost(admin, funds(a), body);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body().get("replayed").asBoolean()).isTrue();
        assertThat(replay.body().get("id").asLong()).isEqualTo(first.body().get("id").asLong());
        assertThat(httpPost(admin, funds(a), body.replace("\"targetAmount\":900", "\"targetAmount\":901")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("funds", a)).isEqualTo(1);
        assertThat(auditTotal(a)).isEqualTo(audits);
        long f = first.body().get("id").asLong();
        String mk = key();
        Reply m1 = mvKey(admin, a, f, "CONTRIBUTION", "100", "2026-12-10", mk, ",\"reason\":\"r\"");
        Reply m2 = mvKey(admin, a, f, "CONTRIBUTION", "100", "2026-12-10", mk, ",\"reason\":\"r\"");
        assertThat(m1.status()).isEqualTo(201);
        assertThat(m2.status()).isEqualTo(200);
        assertThat(m2.body().get("replayed").asBoolean()).isTrue();
        assertThat(m2.body().get("movement").get("id").asLong()).isEqualTo(m1.body().get("movement").get("id").asLong());
        assertThat(mvKey(admin, a, f, "CONTRIBUTION", "101", "2026-12-10", mk, ",\"reason\":\"r\"").code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(rows("fund_movements", a)).isEqualTo(1);
        assertThat(auditCount(a, "FUND_MOVEMENT_CREATED")).isEqualTo(1);
        assertThat(auditCount(a, "FUND_CREATED")).isEqualTo(1);
        // a cancelled movement keeps answering its replay and a repeated cancel is a no-op
        long id = m1.body().get("movement").get("id").asLong();
        assertThat(cancel(admin, a, f, id, "x").status()).isEqualTo(200);
        assertThat(cancel(admin, a, f, id, "x").body().get("replayed").asBoolean()).isTrue();
        assertThat(auditCount(a, "FUND_MOVEMENT_CANCELLED")).isEqualTo(1);
        assertThat(cancel(admin, a, f, id, " ").code()).isEqualTo("FUND_CANCEL_REASON_REQUIRED");
    }

    @Test
    void aFailedAuditRollsBackTheWholeOperation() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        Actor admin = fx.admin();
        failAuditOf(a, "FUND_CREATED");
        assertThat(newFund(admin, a, "Boom " + System.nanoTime(), "CONTINGENCY", "FAMILY", null).status()).isEqualTo(500);
        assertThat(rows("funds", a)).isZero();
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_ef10() CASCADE");
        long f = fund(admin, a, "Ok", "CONTINGENCY", "FAMILY", null);
        long c = ok(mv(admin, a, f, "CONTRIBUTION", "100", "2026-12-10", null));
        failAuditOf(a, "FUND_MOVEMENT_CREATED");
        assertThat(mv(admin, a, f, "CONTRIBUTION", "5", "2026-12-10", null).status()).isEqualTo(500);
        assertThat(rows("fund_movements", a)).isEqualTo(1);
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_ef10() CASCADE");
        failAuditOf(a, "FUND_MOVEMENT_REPLACED");
        assertThat(replace(admin, a, f, c, "CONTRIBUTION", "50", "2026-12-10", null).status()).isEqualTo(500);
        assertThat(jdbc.queryForObject("SELECT status FROM fund_movements WHERE id = ?", String.class, c)).isEqualTo("ACTIVE");   // the cancellation of the replaced movement rolled back too
        assertThat(dbBalance(f)).isEqualByComparingTo("100");
        jdbc.execute("DROP FUNCTION IF EXISTS fail_audit_ef10() CASCADE");
        failAuditOf(a, "FUND_MOVEMENT_CANCELLED");
        assertThat(cancel(admin, a, f, c, "x").status()).isEqualTo(500);
        assertThat(dbBalance(f)).isEqualByComparingTo("100");
    }

    // ------------------------------------------------------------------------------------------------ database backstops
    @Test
    void databaseBackstopsRejectNegativeBalancesAndRewrites() throws Exception {
        Fx fx = fixture();
        long a = fx.accountId();
        long f = fund(fx.admin(), a, "Backstop", "CONTINGENCY", "FAMILY", null);
        long p = fx.admin().participantId();
        String insert = "INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, participant_id, idempotency_key, request_hash) VALUES (?,?,?,?,DATE '2026-12-10',?,?,'h')";
        // an outflow with no balance is rejected by the deferred constraint trigger when the transaction commits
        assertThatThrownBy(() -> jdbc.update(insert, a, f, "WITHDRAWAL", 10, p, "bk-key-0001")).hasMessageContaining("trg_fund_movements_balance");
        jdbc.update(insert, a, f, "CONTRIBUTION", 100, p, "bk-key-0002");
        jdbc.update(insert, a, f, "WITHDRAWAL", 100, p, "bk-key-0003");
        assertThatThrownBy(() -> jdbc.update(insert, a, f, "WITHDRAWAL", 1, p, "bk-key-0004")).hasMessageContaining("trg_fund_movements_balance");
        // cancelling the contribution behind the withdrawal is rejected too
        long contribution = jdbc.queryForObject("SELECT id FROM fund_movements WHERE idempotency_key = 'bk-key-0002'", Long.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE fund_movements SET status = 'CANCELLED', cancelled_at = NOW(), cancel_reason = 'x' WHERE id = ?", contribution)).hasMessageContaining("trg_fund_movements_balance");
        // economic columns are immutable, rows cannot be deleted, a cancelled movement cannot come back
        assertThatThrownBy(() -> jdbc.update("UPDATE fund_movements SET amount = 5 WHERE id = ?", contribution)).hasMessageContaining("trg_fund_movements_immutable");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM fund_movements WHERE id = ?", contribution)).hasMessageContaining("trg_fund_movements_immutable");
        assertThat(dbBalance(f)).isEqualByComparingTo("0");
        // constraints
        assertThatThrownBy(() -> jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, funding_mode, participant_id, idempotency_key, request_hash) "
                + "VALUES (?,?,'CONTRIBUTION',5,DATE '2026-12-10','TRANSFERRED',?,'bk-key-0005','h')", a, f, p)).hasMessageContaining("chk_fund_movements_transfer");
        assertThatThrownBy(() -> jdbc.update(insert, a, f, "CONTRIBUTION", 0, p, "bk-key-0006")).hasMessageContaining("chk_fund_movements_amount");
        assertThatThrownBy(() -> jdbc.update(insert, a, f, "CONTRIBUTION", 5, p, "bk-key-0002")).hasMessageContaining("uq_fund_movements_key");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO fund_movements (account_id, fund_id, movement_type, amount, movement_date, expense_id, participant_id, idempotency_key, request_hash) "
                + "VALUES (?,?,'CONTRIBUTION',5,DATE '2026-12-10',1,?,'bk-key-0007','h')", a, f, p)).hasMessageContaining("chk_fund_movements_expense");
        assertThat(new BigDecimal(jdbc.queryForObject("SELECT COUNT(*) FROM fund_movements WHERE account_id = ?", Long.class, a))).isEqualByComparingTo("2");
    }
}
