package com.easyfinance.debts.application.usecase;

import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-05 mandatory idempotency of POST /capital-movements, verified against PostgreSQL (use case level, committed transactions):
 * missing key, replay, conflict, lost response, changed/closed debt and real-thread concurrency. Every scenario checks the SQL row
 * counts of movements and audit events, so a duplicate would be detected.
 */
class DebtCapitalMovementIdempotencyIT extends InterestOnlyITSupport {

    private static final LocalDate D1 = LocalDate.of(2026, 3, 1);
    private static final String REGISTERED = "DEBT_CAPITAL_MOVEMENT_REGISTERED";

    private long movements(long debtId) {
        return count("debt_capital_movements WHERE debt_id = " + debtId);
    }

    @Test
    void aMissingBlankOrTooShortKeyIsRejectedAndNothingIsWritten() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long audits = auditCount(fx.accountId(), REGISTERED);
        String debtRow = row("debts", debt.id());
        for (String key : new String[]{null, "", "        ", "short", "  abc     ", "k".repeat(101)}) {
            assertCode(() -> disburseKeyed(fx, debt.id(), "1000000", null, key), "CAPITAL_MOVEMENT_IDEMPOTENCY_KEY_REQUIRED");
        }
        assertThat(movements(debt.id())).isEqualTo(1);                                  // only the initial one
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(audits);            // no audit event
        assertThat(row("debts", debt.id())).isEqualTo(debtRow);                          // debt untouched
        assertInvariants(debt.id());
    }

    @Test
    void theSameKeyAndContentIsAnIdempotentReplayWithOneMovementAndOneAuditEvent() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long auditsBefore = auditCount(fx.accountId(), REGISTERED);
        RegisterCapitalMovementResponse first = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "idem-key-0001");
        assertThat(first.replayed()).isFalse();
        for (int i = 0; i < 3; i++) {
            RegisterCapitalMovementResponse again = disburseKeyed(fx, debt.id(), "20000000.00", "Ampliación", "  idem-key-0001  ");
            assertThat(again.replayed()).isTrue();
            assertThat(again.movement().id()).isEqualTo(first.movement().id());
        }
        assertThat(movements(debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + 1);
        assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("50000000");
        assertInvariants(debt.id());
    }

    @Test
    void theSameKeyWithDifferentContentIsA409AndNothingIsWritten() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        disburseKeyed(fx, debt.id(), "20000000", "uno", "idem-key-0002");
        long audits = auditCount(fx.accountId(), REGISTERED);
        String debtRow = row("debts", debt.id());
        assertThatThrownBy(() -> disburseKeyed(fx, debt.id(), "20000001", "uno", "idem-key-0002"))
                .isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT"));
        assertThatThrownBy(() -> disburseKeyed(fx, debt.id(), "20000000", "otro", "idem-key-0002")).isInstanceOf(ConflictException.class);
        assertThat(movements(debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(audits);
        assertThat(row("debts", debt.id())).isEqualTo(debtRow);
        assertInvariants(debt.id());
    }

    @Test
    void retryAfterALostResponseReturnsTheSameMovementAndTheCurrentDebtWithoutDuplicates() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long auditsBefore = auditCount(fx.accountId(), REGISTERED);

        // The first request COMMITS (the use case transaction ended) but the client never sees the response: it is discarded.
        long lostMovementId = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "lost-resp-0001").movement().id();
        assertThat(movements(debt.id())).isEqualTo(2);

        // 1) plain retry
        RegisterCapitalMovementResponse retry = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "lost-resp-0001");
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.movement().id()).isEqualTo(lostMovementId);
        assertThat(retry.debt().totalAmount()).isEqualByComparingTo("50000000");

        // 2) the debt changed afterwards (a capital payment): same movement, CURRENT state of the debt
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "1000000", "0", D1);
        RegisterCapitalMovementResponse afterPayment = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "lost-resp-0001");
        assertThat(afterPayment.replayed()).isTrue();
        assertThat(afterPayment.movement().id()).isEqualTo(lostMovementId);
        assertThat(afterPayment.debt().remainingAmount()).isEqualByComparingTo("49000000");
        assertThat(afterPayment.debt().totalAmount()).isEqualByComparingTo("50000000");
        assertThat(movements(debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + 1);

        // 3) the debt is PAID afterwards: the repetition is still a 200-style replay (not DEBT_PAID)
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "49000000", "0", D1);
        RegisterCapitalMovementResponse afterPaid = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "lost-resp-0001");
        assertThat(afterPaid.replayed()).isTrue();
        assertThat(afterPaid.movement().id()).isEqualTo(lostMovementId);
        assertThat(afterPaid.debt().state()).isEqualTo("PAID");
        assertThat(afterPaid.debt().remainingAmount()).isEqualByComparingTo("0");
        // ... while a NEW key on that PAID debt is rejected without writing anything
        assertCode(() -> disburseKeyed(fx, debt.id(), "10", null, "lost-resp-0002"), "CAPITAL_MOVEMENT_DEBT_PAID");
        assertThat(movements(debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + 1);
        assertInvariants(debt.id());

        // 4) the debt is CANCELLED afterwards (a debt without payments): the repetition still answers
        DebtResponse other = createInterestOnly(fx, "10000000");
        long otherId = disburseKeyed(fx, other.id(), "5000000", null, "lost-resp-0003").movement().id();
        cancelDebt(fx, other.id());
        RegisterCapitalMovementResponse afterCancel = disburseKeyed(fx, other.id(), "5000000", null, "lost-resp-0003");
        assertThat(afterCancel.replayed()).isTrue();
        assertThat(afterCancel.movement().id()).isEqualTo(otherId);
        assertThat(afterCancel.debt().state()).isEqualTo("CANCELLED");
        assertCode(() -> disburseKeyed(fx, other.id(), "5000000", null, "lost-resp-0004"), "CAPITAL_MOVEMENT_DEBT_CANCELLED");
        assertThat(movements(other.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + 1 + 1 + 1); // + initial movement of "other" + its disbursement
    }

    @Test
    void aFirstRequestThatFailedToCommitLeavesNothingAndTheRetryWithTheSameKeyCreatesItOnce() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long audits = auditCount(fx.accountId(), REGISTERED);
        auditPort.fail.set(true); // the audit insert fails AFTER the movement was written: the whole transaction rolls back
        assertThatThrownBy(() -> disburseKeyed(fx, debt.id(), "20000000", null, "rollback-key-01")).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(movements(debt.id())).isEqualTo(1);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(audits);
        assertThat(count("debt_capital_movements WHERE idempotency_key = 'rollback-key-01'")).isZero();
        RegisterCapitalMovementResponse retry = disburseKeyed(fx, debt.id(), "20000000", null, "rollback-key-01");
        assertThat(retry.replayed()).isFalse();
        assertThat(disburseKeyed(fx, debt.id(), "20000000", null, "rollback-key-01").replayed()).isTrue();
        assertThat(movements(debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(audits + 1);
        assertInvariants(debt.id());
    }

    @Test
    void theSameKeyOnAnotherDebtIsIndependentAndDistinctKeysWithIdenticalContentCreateDistinctMovements() {
        Fx fx = fixture();
        DebtResponse a = createInterestOnly(fx, "30000000");
        DebtResponse b = createInterestOnly(fx, "10000000");
        disburseKeyed(fx, a.id(), "5000000", null, "shared-key-01");
        assertThat(disburseKeyed(fx, b.id(), "5000000", null, "shared-key-01").replayed()).isFalse();
        disburseKeyed(fx, a.id(), "5000000", null, "shared-key-02"); // same content, another intent
        assertThat(movements(a.id())).isEqualTo(3);
        assertThat(movements(b.id())).isEqualTo(2);
        assertInvariants(a.id());
        assertInvariants(b.id());
    }

    @Test
    void manyThreadsWithTheSameKeyCreateExactlyOneMovementAndOneAuditEvent() throws Exception {
        Fx fx = fixture();
        int threads = 8;
        for (int round = 0; round < 5; round++) {
            DebtResponse debt = createInterestOnly(fx, "30000000");
            long auditsBefore = auditCount(fx.accountId(), REGISTERED);
            String key = "same-key-race-" + round + "-" + System.nanoTime();
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> disburseKeyed(fx, debt.id(), "1000000", "x", key));
            }
            List<Object> results = raceAll(tasks);
            assertThat(results).noneMatch(r -> r instanceof DomainException);
            assertThat(results.stream().filter(r -> !((RegisterCapitalMovementResponse) r).replayed()).count()).isEqualTo(1);
            assertThat(results.stream().filter(r -> ((RegisterCapitalMovementResponse) r).replayed()).count()).isEqualTo(threads - 1);
            assertThat(results.stream().map(r -> ((RegisterCapitalMovementResponse) r).movement().id()).distinct().count()).isEqualTo(1);
            assertThat(movements(debt.id())).isEqualTo(2);
            assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id() + " AND idempotency_key = '" + key + "'")).isEqualTo(1);
            assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + 1); // exactly one event for the single disbursement
            assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("31000000");
            assertInvariants(debt.id());
        }
    }

    @Test
    void manyThreadsWithDistinctKeysAllApply() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long auditsBefore = auditCount(fx.accountId(), REGISTERED);
        int threads = 8;
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String key = "distinct-key-" + i + "-" + System.nanoTime();
            tasks.add(() -> disburseKeyed(fx, debt.id(), "1000000", "x", key)); // identical content, different intents
        }
        List<Object> results = raceAll(tasks);
        assertThat(results).noneMatch(r -> r instanceof DomainException);
        assertThat(results).allMatch(r -> !((RegisterCapitalMovementResponse) r).replayed());
        assertThat(movements(debt.id())).isEqualTo(1 + threads);
        assertThat(auditCount(fx.accountId(), REGISTERED)).isEqualTo(auditsBefore + threads);
        assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("38000000");
        assertInvariants(debt.id());
    }

    @Test
    void theDatabaseItselfRefusesAnyCashEffectOtherThanNone() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM debt_capital_movements WHERE debt_id = ? AND cash_effect <> 'NONE'", Long.class, debt.id())).isZero();
        assertThatThrownBy(() -> jdbc.update("UPDATE debt_capital_movements SET cash_effect = 'CASH_INFLOW' WHERE debt_id = ?", debt.id()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
}
