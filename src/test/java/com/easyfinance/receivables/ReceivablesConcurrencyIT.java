package com.easyfinance.receivables;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/** Real threads against PostgreSQL. Any non-domain exception (deadlock, serialization, constraint) fails the test: raceAll only tolerates DomainException. */
class ReceivablesConcurrencyIT extends ReceivablesITSupport {

    private static long codeCount(List<Object> results, String code) {
        return results.stream().filter(r -> r instanceof DomainException e && e.code().equals(code)).count();
    }

    @Test
    void sameIdempotencyKeyCreatesExactlyOneReceivable() throws Exception {
        Fx fx = fixture();
        long cp = counterparty(fx, "Concurrente");
        currentUser.set(fx.partA());
        String k = key();
        CreateReceivable cmd = new CreateReceivable(fx.accountId(), k, cp, fx.partA(), "Única", null, null, null, PriorRecoveryEvidence.NONE, null, DatePrecision.UNKNOWN, opening("500.00"), null);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> receivables.create(cmd));
        }
        List<Object> results = raceAll(tasks);
        assertThat(count("receivables WHERE account_id = " + fx.accountId())).isEqualTo(1);
        assertThat(count("receivable_movements WHERE account_id = " + fx.accountId())).isEqualTo(1);
        assertThat(results).allSatisfy(r -> assertThat(r).isInstanceOf(ReceivableResult.class));
        assertThat(results.stream().map(r -> ((ReceivableResult) r).receivable().id()).distinct()).hasSize(1);
        assertThat(results.stream().filter(r -> !((ReceivableResult) r).replayed())).hasSize(1);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_CREATED")).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentContentOnlyOneWins() throws Exception {
        Fx fx = fixture();
        long cp = counterparty(fx, "Conflicto");
        currentUser.set(fx.partA());
        String k = key();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            String amount = (i * 100) + ".00";
            tasks.add(() -> receivables.create(new CreateReceivable(fx.accountId(), k, cp, fx.partA(), "R", null, null, null, PriorRecoveryEvidence.NONE, null, DatePrecision.UNKNOWN, opening(amount), null)));
        }
        List<Object> results = raceAll(tasks);
        assertThat(count("receivables WHERE account_id = " + fx.accountId())).isEqualTo(1);
        assertThat(codeCount(results, "IDEMPOTENCY_KEY_CONFLICT")).isEqualTo(3);
    }

    @Test
    void concurrentCollectionsNeverOverdrawTheBalance() throws Exception {
        Fx fx = fixture();
        long cp = counterparty(fx, "Cobros");
        var r = createReceivable(fx, cp, "C", opening("1000.00"));
        currentUser.set(fx.partA());
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> movements.register(new RegisterMovement(fx.accountId(), r.id(), key(), collection("300.00", "0.00", null, DatePrecision.UNKNOWN), null)));
        }
        List<Object> results = raceAll(tasks);
        assertThat(results.stream().filter(x -> x instanceof MovementResult).count()).isEqualTo(3);
        assertThat(codeCount(results, "COLLECTION_EXCEEDS_OUTSTANDING")).isEqualTo(7);
        assertThat(get(fx, r.id()).amounts().outstandingPrincipal()).isEqualByComparingTo("100");
        assertThat(get(fx, r.id()).ledgerRevision()).isEqualTo(4);        // creation + 3 collections
        assertInvariants(r.id());
    }

    @Test
    void concurrentCollectionsExactlyFillingTheBalanceSettleIt() throws Exception {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Exacto"), "E", opening("1000.00"));
        currentUser.set(fx.partA());
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> movements.register(new RegisterMovement(fx.accountId(), r.id(), key(), collection("100.00", "1.00", null, DatePrecision.UNKNOWN), null)));
        }
        raceAll(tasks);
        var view = get(fx, r.id());
        assertThat(view.state()).isEqualTo(ReceivableState.PAID);
        assertThat(view.amounts().interestCollectedRegistered()).isEqualByComparingTo("10");
        assertInvariants(r.id());
    }

    @Test
    void concurrentCancelOfTheSameMovementCancelsOnce() throws Exception {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Cancel"), "X", opening("1000.00"));
        var c = register(fx, r.id(), collection("100.00", "0.00", null, DatePrecision.UNKNOWN));
        currentUser.set(fx.partA());
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> movements.cancel(new CancelMovement(fx.accountId(), r.id(), c.movement().id(), key(), "Registrado por error")));
        }
        List<Object> results = raceAll(tasks);
        assertThat(results.stream().filter(x -> x instanceof MovementResult).count()).isEqualTo(1);
        assertThat(codeCount(results, "MOVEMENT_ALREADY_CANCELLED")).isEqualTo(3);
        assertThat(get(fx, r.id()).amounts().outstandingPrincipal()).isEqualByComparingTo("1000");
        assertInvariants(r.id());
    }

    @Test
    void concurrentReplaceOfTheSameMovementReplacesOnce() throws Exception {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Replace"), "X", opening("1000.00"));
        var c = register(fx, r.id(), collection("100.00", "0.00", null, DatePrecision.UNKNOWN));
        currentUser.set(fx.partA());
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            String amount = (i * 10) + ".00";
            tasks.add(() -> movements.replace(new ReplaceMovement(fx.accountId(), r.id(), c.movement().id(), key(), collection(amount, "0.00", null, DatePrecision.UNKNOWN), "Corrección de monto", null)));
        }
        List<Object> results = raceAll(tasks);
        assertThat(results.stream().filter(x -> x instanceof MovementResult).count()).isEqualTo(1);
        assertThat(codeCount(results, "MOVEMENT_ALREADY_CANCELLED")).isEqualTo(3);
        assertThat(count("receivable_movements WHERE replaces_movement_id = " + c.movement().id())).isEqualTo(1);
        assertInvariants(r.id());
    }

    /** Deactivating a counterparty vs creating a receivable for it: never an INACTIVE counterparty holding an ACTIVE receivable; no deadlocks. */
    @Test
    void deactivatingACounterpartyRacesCleanlyWithCreatingAReceivable() throws Exception {
        Fx fx = fixture();
        int createdWins = 0, deactivatedWins = 0;
        for (int i = 0; i < 12; i++) {
            long cp = counterparty(fx, "Carrera " + i + "-" + System.nanoTime());
            currentUser.set(fx.partA());
            List<Callable<Object>> tasks = List.of(
                    () -> receivables.create(new CreateReceivable(fx.accountId(), key(), cp, fx.partA(), "R", null, null, null, PriorRecoveryEvidence.NONE, null, DatePrecision.UNKNOWN, opening("10.00"), null)),
                    () -> counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, key())));
            List<Object> results = raceAll(tasks);
            long active = count("receivables WHERE counterparty_id = " + cp + " AND state = 'ACTIVE'");
            String status = jdbc.queryForObject("SELECT status FROM counterparties WHERE id = ?", String.class, cp);
            assertThat(active == 1 && status.equals("INACTIVE")).as("iteration %d: inactive counterparty with an active receivable", i).isFalse();
            if (active == 1) {
                createdWins++;
                assertThat(codeCount(results, "COUNTERPARTY_HAS_ACTIVE_RECEIVABLES")).isEqualTo(1);
            } else {
                deactivatedWins++;
                assertThat(codeCount(results, "COUNTERPARTY_INACTIVE")).isEqualTo(1);
            }
        }
        assertThat(createdWins + deactivatedWins).isEqualTo(12);
    }

    @Test
    void concurrentDeactivationWithTheSameKeyIsIdempotent() throws Exception {
        Fx fx = fixture();
        long cp = counterparty(fx, "Misma clave");
        currentUser.set(fx.partA());
        String k = key();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(() -> counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, k)));
        }
        List<Object> results = raceAll(tasks);
        assertThat(results).allSatisfy(r -> assertThat(r).isInstanceOf(CounterpartyResult.class));
        assertThat(auditCount(fx.accountId(), "COUNTERPARTY_DEACTIVATED")).isEqualTo(1);
    }

    @Test
    void concurrentTermsRegistrationKeepsOneActiveVersionPerPosition() throws Exception {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Términos"), "T", opening("100.00"));
        currentUser.set(fx.partA());
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tasks.add(() -> terms.register(new RegisterTerms(fx.accountId(), r.id(), key(),
                    new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "Acordado", null, null))));
        }
        raceAll(tasks);
        List<Integer> positions = jdbc.queryForList("SELECT logical_position FROM receivable_terms WHERE receivable_id = ? AND status = 'ACTIVE' ORDER BY 1", Integer.class, r.id());
        assertThat(positions).doesNotHaveDuplicates().containsExactly(1, 2, 3, 4, 5);
        assertThat(jdbc.queryForList("SELECT version_number FROM receivable_terms WHERE receivable_id = ? ORDER BY 1", Integer.class, r.id())).containsExactly(1, 2, 3, 4, 5);
    }
}
