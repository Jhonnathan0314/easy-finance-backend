package com.easyfinance.receivables;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Authorization matrix, reusing the account policy of Easy Finance (same as debts): reads need an ACTIVE membership; writes also need an
 * ACTIVE account; there is no role distinction (a member and an admin can do the same). A rejected operation must leave NO trace.
 */
class ReceivablesAuthorizationIT extends ReceivablesITSupport {

    record Ids(long counterparty, long receivable, long collection, long terms) {
    }

    private Ids seed(Fx fx) {
        long cp = counterparty(fx, "Seed " + System.nanoTime());
        var r = createReceivable(fx, cp, "Seed", opening("1000.00"),
                new TermsSpec(TermsScope.ORIGINAL, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.UNKNOWN, null, null, DatePrecision.UNKNOWN, "Acuerdo verbal", null, null));
        var c = register(fx, r.id(), collection("10.00", "0.00", null, DatePrecision.UNKNOWN));
        return new Ids(cp, r.id(), c.movement().id(), r.originalTerms().id());
    }

    private Map<String, Consumer<Fx>> reads(Ids ids) {
        Map<String, Consumer<Fx>> ops = new LinkedHashMap<>();
        ops.put("counterparties.list", fx -> counterparties.list(fx.accountId(), null));
        ops.put("counterparties.get", fx -> counterparties.get(fx.accountId(), ids.counterparty()));
        ops.put("receivables.list", fx -> receivables.list(fx.accountId(), null, null, null, false, 0, 10));
        ops.put("receivables.get", fx -> receivables.get(fx.accountId(), ids.receivable()));
        ops.put("movements.list", fx -> movements.list(fx.accountId(), ids.receivable()));
        ops.put("movements.preview", fx -> movements.preview(new PreviewMovement(fx.accountId(), ids.receivable(), null, collection("1.00", "0.00", null, DatePrecision.UNKNOWN), null)));
        ops.put("terms.list", fx -> terms.list(fx.accountId(), ids.receivable()));
        ops.put("summary", fx -> summaries.summary(fx.accountId(), null, null));
        return ops;
    }

    private Map<String, Consumer<Fx>> writes(Ids ids) {
        Map<String, Consumer<Fx>> ops = new LinkedHashMap<>();
        ops.put("counterparties.create", fx -> counterparties.create(new CreateCounterparty(fx.accountId(), key(), "Nueva " + System.nanoTime(), null, null)));
        ops.put("counterparties.update", fx -> counterparties.update(new UpdateCounterparty(fx.accountId(), ids.counterparty(), "Renombrada " + System.nanoTime(), null, null)));
        ops.put("counterparties.deactivate", fx -> counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), ids.counterparty(), key())));
        ops.put("counterparties.reactivate", fx -> counterparties.reactivate(new ChangeCounterpartyStatus(fx.accountId(), ids.counterparty(), key())));
        ops.put("receivables.create", fx -> receivables.create(new CreateReceivable(fx.accountId(), key(), ids.counterparty(), fx.partA(), "N", null, null, null, null, null,
                DatePrecision.UNKNOWN, opening("5.00"), null)));
        ops.put("receivables.update", fx -> receivables.update(new UpdateReceivable(fx.accountId(), ids.receivable(), "Otro nombre " + System.nanoTime(), null, null, null, false, null)));
        ops.put("receivables.cancel", fx -> receivables.cancel(new CancelReceivable(fx.accountId(), ids.receivable(), key(), "Ya no aplica")));
        ops.put("movements.register(collection)", fx -> movements.register(new RegisterMovement(fx.accountId(), ids.receivable(), key(), collection("1.00", "0.00", null, DatePrecision.UNKNOWN), null)));
        ops.put("movements.register(disbursement)", fx -> movements.register(new RegisterMovement(fx.accountId(), ids.receivable(), key(), disbursement("1.00", null, DatePrecision.UNKNOWN), null)));
        ops.put("movements.cancel", fx -> movements.cancel(new CancelMovement(fx.accountId(), ids.receivable(), ids.collection(), key(), "Registrado por error")));
        ops.put("movements.replace", fx -> movements.replace(new ReplaceMovement(fx.accountId(), ids.receivable(), ids.collection(), key(),
                collection("5.00", "0.00", null, DatePrecision.UNKNOWN), "Corrección de monto", null)));
        ops.put("terms.register", fx -> terms.register(new RegisterTerms(fx.accountId(), ids.receivable(), key(),
                new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "Acuerdo nuevo", null, null))));
        ops.put("terms.void", fx -> terms.voidVersion(new VoidTerms(fx.accountId(), ids.receivable(), ids.terms(), key(), "Registrada por error")));
        return ops;
    }

    private record Footprint(long movements, long terms, long keys, long audits, long ledgerRevision, String balance, long counterparties, long receivables) {
    }

    private Footprint footprint(Fx fx, Ids ids) {
        var row = jdbc.queryForMap("SELECT ledger_revision, principal_outstanding, state FROM receivables WHERE id = ?", ids.receivable());
        return new Footprint(count("receivable_movements WHERE account_id = " + fx.accountId()), count("receivable_terms WHERE account_id = " + fx.accountId()),
                count("receivable_idempotency_keys WHERE account_id = " + fx.accountId()), count("audit_events WHERE account_id = " + fx.accountId()),
                ((Number) row.get("ledger_revision")).longValue(), row.get("principal_outstanding") + "|" + row.get("state"),
                count("counterparties WHERE account_id = " + fx.accountId()), count("receivables WHERE account_id = " + fx.accountId()));
    }

    private void assertRejectedWithoutTrace(Fx fx, Ids ids, Map<String, Consumer<Fx>> ops, long actor, String expectedCode) {
        for (var op : ops.entrySet()) {
            Footprint before = footprint(fx, ids);
            currentUser.set(actor);
            assertThatThrownBy(() -> op.getValue().accept(fx)).as(op.getKey()).isInstanceOfSatisfying(DomainException.class,
                    ex -> { if (expectedCode != null) { assertThat(ex.code()).as(op.getKey()).isEqualTo(expectedCode); } });
            assertThat(footprint(fx, ids)).as("no trace after rejected " + op.getKey()).isEqualTo(before);
        }
    }

    @Test
    void aStrangerFromAnotherAccountCannotReadOrWriteAnything() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        assertRejectedWithoutTrace(fx, ids, reads(ids), fx.otherPart(), "ACCOUNT_NOT_FOUND");
        assertRejectedWithoutTrace(fx, ids, writes(ids), fx.otherPart(), "ACCOUNT_NOT_FOUND");
    }

    @Test
    void anInactiveMembershipLosesReadsAndWrites() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        jdbc.update("UPDATE account_participants SET status = 'INACTIVE' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partB());
        assertRejectedWithoutTrace(fx, ids, reads(ids), fx.partB(), "ACCOUNT_NOT_FOUND");
        assertRejectedWithoutTrace(fx, ids, writes(ids), fx.partB(), "ACCOUNT_NOT_FOUND");
    }

    @Test
    void anInactiveAccountAllowsReadsButRejectsEveryWrite() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        jdbc.update("UPDATE accounts SET status = 'INACTIVE' WHERE id = ?", fx.accountId());
        currentUser.set(fx.partA());
        reads(ids).values().forEach(op -> op.accept(fx));
        assertRejectedWithoutTrace(fx, ids, writes(ids), fx.partA(), "ACCOUNT_NOT_ACTIVE");
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", fx.accountId());
        assertRejectedWithoutTrace(fx, ids, writes(ids), fx.partA(), "ACCOUNT_NOT_ACTIVE");
    }

    @Test
    void memberAndAdminHaveTheSameRightsAsInDebts() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        // partB is a plain ACCOUNT_MEMBER: reads and the whole lifecycle are allowed (no admin-only operation exists in this module)
        currentUser.set(fx.partB());
        reads(ids).values().forEach(op -> op.accept(fx));
        var created = receivables.create(new CreateReceivable(fx.accountId(), key(), ids.counterparty(), fx.partB(), "Del miembro", null, null, null, null, null,
                DatePrecision.UNKNOWN, opening("5.00"), null));
        movements.register(new RegisterMovement(fx.accountId(), created.receivable().id(), key(), collection("1.00", "0.00", null, DatePrecision.UNKNOWN), null));
        // and an admin can do the same
        jdbc.update("UPDATE account_participants SET role = 'ACCOUNT_ADMIN' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partB());
        currentUser.set(fx.partB());
        terms.register(new RegisterTerms(fx.accountId(), ids.receivable(), key(),
                new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "Acuerdo nuevo", null, null)));
        assertInvariants(created.receivable().id());
    }

    @Test
    void unauthenticatedCallsAreRejectedWithoutTrace() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        Footprint before = footprint(fx, ids);
        currentUser.clear();
        for (var op : writes(ids).entrySet()) {
            assertThatThrownBy(() -> op.getValue().accept(fx)).as(op.getKey()).isInstanceOf(DomainException.class);
        }
        for (var op : reads(ids).entrySet()) {
            assertThatThrownBy(() -> op.getValue().accept(fx)).as(op.getKey()).isInstanceOf(DomainException.class);
        }
        assertThat(footprint(fx, ids)).isEqualTo(before);
    }

    @Test
    void identifiersOfAnotherAccountAreNeverAccessibleThroughMyAccount() {
        Fx mine = fixture();
        Fx theirs = fixture();
        Ids foreign = seed(theirs);
        Ids own = seed(mine);
        Footprint foreignBefore = footprint(theirs, foreign);
        currentUser.set(mine.partA());
        // my account, their ids
        assertCode(() -> receivables.get(mine.accountId(), foreign.receivable()), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> counterparties.get(mine.accountId(), foreign.counterparty()), "COUNTERPARTY_NOT_FOUND");
        assertCode(() -> movements.list(mine.accountId(), foreign.receivable()), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> terms.list(mine.accountId(), foreign.receivable()), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> movements.register(new RegisterMovement(mine.accountId(), foreign.receivable(), key(), collection("1.00", "0.00", null, DatePrecision.UNKNOWN), null)), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> movements.cancel(new CancelMovement(mine.accountId(), foreign.receivable(), foreign.collection(), key(), "Registrado por error")), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> movements.replace(new ReplaceMovement(mine.accountId(), foreign.receivable(), foreign.collection(), key(), collection("2.00", "0.00", null, DatePrecision.UNKNOWN), "Corrección de monto", null)), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> terms.voidVersion(new VoidTerms(mine.accountId(), foreign.receivable(), foreign.terms(), key(), "Registrada por error")), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> receivables.cancel(new CancelReceivable(mine.accountId(), foreign.receivable(), key(), "Ya no aplica")), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> counterparties.deactivate(new ChangeCounterpartyStatus(mine.accountId(), foreign.counterparty(), key())), "COUNTERPARTY_NOT_FOUND");
        // my receivable, their movement / terms / counterparty / owner / payment method
        assertCode(() -> movements.cancel(new CancelMovement(mine.accountId(), own.receivable(), foreign.collection(), key(), "Registrado por error")), "RECEIVABLE_MOVEMENT_NOT_FOUND");
        assertCode(() -> terms.voidVersion(new VoidTerms(mine.accountId(), own.receivable(), foreign.terms(), key(), "Registrada por error")), "RECEIVABLE_TERMS_NOT_FOUND");
        assertCode(() -> receivables.create(new CreateReceivable(mine.accountId(), key(), foreign.counterparty(), mine.partA(), "X", null, null, null, null, null, DatePrecision.UNKNOWN, opening("1.00"), null)), "COUNTERPARTY_NOT_FOUND");
        assertCode(() -> receivables.create(new CreateReceivable(mine.accountId(), key(), own.counterparty(), theirs.partA(), "X", null, null, null, null, null, DatePrecision.UNKNOWN, opening("1.00"), null)), "PARTICIPANT_NOT_ACTIVE");
        assertCode(() -> register(mine, own.receivable(), new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), day("2025-05-05"), DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, theirs.pmDebit(), mine.partA(), null)), "PAYMENT_METHOD_NOT_ACTIVE");
        assertThat(footprint(theirs, foreign)).isEqualTo(foreignBefore);
    }

    @Test
    void anInactiveOwnerParticipantCannotOwnANewReceivable() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        jdbc.update("UPDATE account_participants SET status = 'INACTIVE' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partB());
        currentUser.set(fx.partA());
        long before = count("receivables WHERE account_id = " + fx.accountId());
        assertCode(() -> receivables.create(new CreateReceivable(fx.accountId(), key(), ids.counterparty(), fx.partB(), "X", null, null, null, null, null, DatePrecision.UNKNOWN, opening("1.00"), null)),
                "PARTICIPANT_NOT_ACTIVE");
        assertCode(() -> register(fx, ids.receivable(), new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), day("2025-05-05"), DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partB(), null)),
                "PARTICIPANT_NOT_ACTIVE");
        assertThat(count("receivables WHERE account_id = " + fx.accountId())).isEqualTo(before);
    }

    @Test
    void idempotentReplayIsReauthorized() {
        Fx fx = fixture();
        Ids ids = seed(fx);
        currentUser.set(fx.partA());
        String k = key();
        var cmd = new RegisterMovement(fx.accountId(), ids.receivable(), k, collection("1.00", "0.00", null, DatePrecision.UNKNOWN), null);
        movements.register(cmd);
        long keys = count("receivable_idempotency_keys WHERE account_id = " + fx.accountId());
        jdbc.update("UPDATE account_participants SET status = 'INACTIVE' WHERE account_id = ? AND participant_id = ?", fx.accountId(), fx.partA());
        assertCode(() -> movements.register(cmd), "ACCOUNT_NOT_FOUND");                         // the right key does not bypass authorization
        assertThat(count("receivable_idempotency_keys WHERE account_id = " + fx.accountId())).isEqualTo(keys);
    }
}
