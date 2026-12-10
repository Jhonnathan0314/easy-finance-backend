package com.easyfinance.debts.application.usecase;

import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EF-05 lock order (debt row first, then movements/expenses) demonstrated with real threads against PostgreSQL.
 * Each pair runs several rounds on fresh debts. A deadlock would surface as a non-domain exception (the race helper rethrows it), failing the test.
 */
class DebtInterestOnlyConcurrencyIT extends InterestOnlyITSupport {

    private static final int ROUNDS = 25;
    private static final LocalDate D1 = LocalDate.of(2026, 3, 1);

    private static String outcome(Object r) {
        return r instanceof DomainException ex ? "REJECTED:" + ex.code() : "OK";
    }

    private static void tally(Map<String, Integer> tallies, List<Object> results) {
        tallies.merge(outcome(results.get(0)) + " | " + outcome(results.get(1)), 1, Integer::sum);
    }

    private static void report(String pair, Map<String, Integer> tallies) {
        System.out.println("EF05 CONCURRENCY " + pair + " (" + ROUNDS + " rounds, no deadlocks): " + tallies);
    }

    @Test
    void twoSimultaneousDisbursements() throws Exception {
        Fx fx = fixture();
        Map<String, Integer> tallies = new TreeMap<>();
        for (int i = 0; i < ROUNDS; i++) {
            DebtResponse debt = createInterestOnly(fx, "30000000");
            List<Object> results = race(() -> disburse(fx, debt.id(), "10000000", null, null), () -> disburse(fx, debt.id(), "20000000", null, null));
            tally(tallies, results);
            assertThat(results).noneMatch(r -> r instanceof DomainException);
            assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("60000000");
            assertInvariants(debt.id());
            assertThat(debt(fx, debt.id()).capital().consistent()).isTrue();
        }
        report("disbursement + disbursement", tallies);
    }

    @Test
    void disbursementAndCapitalPayment() throws Exception {
        Fx fx = fixture();
        Map<String, Integer> tallies = new TreeMap<>();
        for (int i = 0; i < ROUNDS; i++) {
            DebtResponse debt = createInterestOnly(fx, "30000000");
            // paying the whole 30M settles the debt; a disbursement that runs afterwards is rejected, one that runs first is accepted
            List<Object> results = race(() -> disburse(fx, debt.id(), "10000000", null, null), () -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "30000000", "0", D1));
            tally(tallies, results);
            DebtResponse d = debt(fx, debt.id());
            boolean disbursed = !(results.get(0) instanceof DomainException);
            if (results.get(1) instanceof DomainException) {
                throw new AssertionError("the payment of the initial balance can never be rejected: " + results.get(1));
            }
            if (disbursed) {
                assertThat(d.remainingAmount()).isEqualByComparingTo("10000000");
                assertThat(d.totalAmount()).isEqualByComparingTo("40000000");
                assertThat(d.state()).isEqualTo("ACTIVE");
            } else {
                assertThat(((DomainException) results.get(0)).code()).isEqualTo("CAPITAL_MOVEMENT_DEBT_PAID");
                assertThat(d.remainingAmount()).isEqualByComparingTo("0");
                assertThat(d.totalAmount()).isEqualByComparingTo("30000000");
                assertThat(d.state()).isEqualTo("PAID");
            }
            assertInvariants(debt.id());
        }
        report("disbursement + capital payment", tallies);
    }

    @Test
    void disbursementCancellationAndCapitalPayment() throws Exception {
        Fx fx = fixture();
        Map<String, Integer> tallies = new TreeMap<>();
        for (int i = 0; i < ROUNDS; i++) {
            DebtResponse debt = createInterestOnly(fx, "30000000");
            RegisterCapitalMovementResponse extra = disburse(fx, debt.id(), "20000000", null, null);
            // 50M: paying 40M and cancelling the 20M disbursement cannot both hold; exactly one of the two is rejected, whichever runs second
            List<Object> results = race(() -> {
                cancelMovement(fx, debt.id(), extra.movement().id());
                return "cancelled";
            }, () -> pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "40000000", "0", D1));
            tally(tallies, results);
            assertThat(results.stream().filter(r -> r instanceof DomainException).count()).isEqualTo(1);
            DebtResponse d = debt(fx, debt.id());
            if (results.get(0) instanceof DomainException ex) {
                assertThat(ex.code()).isEqualTo("CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE");
                assertThat(d.totalAmount()).isEqualByComparingTo("50000000");
                assertThat(d.remainingAmount()).isEqualByComparingTo("10000000");
            } else {
                assertThat(((DomainException) results.get(1)).code()).isEqualTo("DEBT_PAYMENT_EXCEEDS_REMAINING_BALANCE");
                assertThat(d.totalAmount()).isEqualByComparingTo("30000000");
                assertThat(d.remainingAmount()).isEqualByComparingTo("30000000");
            }
            assertInvariants(debt.id());
            assertThat(d.capital().consistent()).isTrue();
        }
        report("disbursement cancellation + capital payment", tallies);
    }

    @Test
    void disbursementAndDebtCancellation() throws Exception {
        Fx fx = fixture();
        Map<String, Integer> tallies = new TreeMap<>();
        for (int i = 0; i < ROUNDS; i++) {
            DebtResponse debt = createInterestOnly(fx, "30000000");
            List<Object> results = race(() -> disburse(fx, debt.id(), "10000000", null, null), () -> {
                cancelDebt(fx, debt.id());
                return "cancelled";
            });
            tally(tallies, results);
            DebtResponse d = debt(fx, debt.id());
            assertThat(d.state()).isEqualTo("CANCELLED");
            assertThat(results.get(1)).isEqualTo("cancelled"); // a debt without payments can always be cancelled
            if (results.get(0) instanceof DomainException ex) {
                assertThat(ex.code()).isEqualTo("CAPITAL_MOVEMENT_DEBT_CANCELLED");
                assertThat(d.totalAmount()).isEqualByComparingTo("30000000");
            } else {
                assertThat(d.totalAmount()).isEqualByComparingTo("40000000");
            }
            assertInvariants(debt.id());
            assertThat(d.capital().consistent()).isTrue();
        }
        report("disbursement + debt cancellation", tallies);
    }
}
