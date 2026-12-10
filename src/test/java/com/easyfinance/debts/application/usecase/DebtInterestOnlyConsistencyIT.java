package com.easyfinance.debts.application.usecase;

import com.easyfinance.debts.application.query.ListDebtsQuery;
import com.easyfinance.debts.application.response.DebtCapitalMovementResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.application.response.RegisterCapitalMovementResponse;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EF-05 final adjustments (synthetic data, real PostgreSQL): capital invariants, atomic audit, DEBT_CAPITAL_INCONSISTENT,
 * new cancellation rule, idempotent registration, expected-interest semantics and SQL statement counts.
 */
class DebtInterestOnlyConsistencyIT extends InterestOnlyITSupport {

    private static final LocalDate D1 = LocalDate.of(2026, 3, 1);
    private static final LocalDate D2 = LocalDate.of(2026, 4, 1);

    // ------------------------------------------------------------------------------------------ invariants

    @Test
    void creatingTheInitialMovementDoesNotDuplicateTheCapital() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        assertThat(debt.totalAmount()).isEqualByComparingTo("30000000");
        assertThat(debt.remainingAmount()).isEqualByComparingTo("30000000");
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(1);
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id() + " AND movement_type = 'INITIAL_PRINCIPAL' AND status = 'ACTIVE'")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM debt_capital_movements WHERE debt_id = ?", java.math.BigDecimal.class, debt.id())).isEqualByComparingTo("30000000");
        assertThat(debt.capital().totalDisbursed()).isEqualByComparingTo("30000000");
        assertInvariants(debt.id());
    }

    @Test
    void theFourInvariantsHoldThroughDisbursementsInterestCapitalPaymentsAndCancellations() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long id = debt.id();
        RegisterCapitalMovementResponse extra = disburse(fx, id, "20000000", LocalDate.of(2025, 12, 1), com.easyfinance.debts.domain.model.CapitalMovementDatePrecision.APPROXIMATE);
        assertInvariants(id);
        // (c) interest never amortizes capital
        DebtResponse afterInterest = pay(fx, id, DebtPaymentType.INSTALLMENT, "0", "500000", D1).debt();
        assertThat(afterInterest.remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(afterInterest.capital().capitalAmortized()).isEqualByComparingTo("0");
        assertInvariants(id);
        // mixed: only the capital part amortizes
        DebtResponse mixed = pay(fx, id, DebtPaymentType.INSTALLMENT, "5000000", "450000", D2).debt();
        assertThat(mixed.remainingAmount()).isEqualByComparingTo("45000000");
        assertThat(mixed.capital().capitalAmortized()).isEqualByComparingTo("5000000");
        assertThat(mixed.interest().interestPaidTotal()).isEqualByComparingTo("950000");
        assertInvariants(id);
        // (d) a CANCELLED movement does not add: the 20M one cannot be cancelled (45M pending covers it: 25M left); cancel it
        cancelMovement(fx, id, extra.movement().id());
        DebtResponse cancelled = debt(fx, id);
        assertThat(cancelled.totalAmount()).isEqualByComparingTo("30000000");
        assertThat(cancelled.remainingAmount()).isEqualByComparingTo("25000000");
        assertThat(cancelled.capital().totalDisbursed()).isEqualByComparingTo("30000000");
        assertThat(cancelled.capital().consistent()).isTrue();
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM debt_capital_movements WHERE debt_id = ? AND status = 'CANCELLED'", java.math.BigDecimal.class, id)).isEqualByComparingTo("20000000");
        assertInvariants(id);
        // reverting a payment keeps the invariants
        var payments = jdbc.queryForList("SELECT id FROM debt_payments WHERE debt_id = ? ORDER BY id", Long.class, id);
        currentUser.set(fx.partA());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), id, payments.get(1));
        assertThat(debt(fx, id).remainingAmount()).isEqualByComparingTo("30000000");
        assertInvariants(id);
    }

    @Test
    void movementTotalsAndAuditEventAreWrittenInOneTransactionForRegisterAndCancel() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        String debtRow = row("debts", debt.id());
        long movements = count("debt_capital_movements WHERE debt_id = " + debt.id());
        long audits = count("audit_events WHERE account_id = " + fx.accountId());
        auditPort.fail.set(true);
        assertThatThrownBy(() -> disburse(fx, debt.id(), "20000000", null, null)).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(row("debts", debt.id())).isEqualTo(debtRow);
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(movements);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId())).isEqualTo(audits);

        RegisterCapitalMovementResponse extra = disburse(fx, debt.id(), "20000000", null, null);
        String afterRegister = row("debts", debt.id());
        String movementRow = row("debt_capital_movements", extra.movement().id());
        long auditsAfterRegister = count("audit_events WHERE account_id = " + fx.accountId());
        auditPort.fail.set(true);
        assertThatThrownBy(() -> cancelMovement(fx, debt.id(), extra.movement().id())).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(row("debts", debt.id())).isEqualTo(afterRegister);
        assertThat(row("debt_capital_movements", extra.movement().id())).isEqualTo(movementRow);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId())).isEqualTo(auditsAfterRegister);
        assertInvariants(debt.id());
    }

    @Test
    void anOperationThatDetectsInconsistentCapitalIsRejectedWithoutWritingAnything() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        var extra = disburse(fx, debt.id(), "20000000", null, null);
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "1000000", "0", D1);
        long paymentId = jdbc.queryForObject("SELECT id FROM debt_payments WHERE debt_id = ?", Long.class, debt.id());
        // corruption 1: total_amount no longer equals the sum of ACTIVE movements
        jdbc.update("UPDATE debts SET total_amount = total_amount + 7, scheduled_total_amount = scheduled_total_amount + 7, remaining_amount = remaining_amount + 7 WHERE id = ?", debt.id());
        assertRejectedUntouched(fx, debt.id(), extra.movement().id(), paymentId);
        // corruption 2: totals ok again, remaining_amount != total - amortized
        jdbc.update("UPDATE debts SET total_amount = total_amount - 7, scheduled_total_amount = scheduled_total_amount - 7, remaining_amount = remaining_amount - 7 - 5 WHERE id = ?", debt.id());
        assertRejectedUntouched(fx, debt.id(), extra.movement().id(), paymentId);
        // the read side reports it too
        assertThat(debt(fx, debt.id()).capital().consistent()).isFalse();
        // repaired: operations work again
        jdbc.update("UPDATE debts SET remaining_amount = remaining_amount + 5 WHERE id = ?", debt.id());
        assertThat(debt(fx, debt.id()).capital().consistent()).isTrue();
        assertThat(pay(fx, debt.id(), DebtPaymentType.INSTALLMENT, "0", "1", D2).payment().id()).isNotNull();
    }

    private void assertRejectedUntouched(Fx fx, long debtId, long movementId, long paymentId) {
        String debtRow = row("debts", debtId);
        long movements = count("debt_capital_movements WHERE debt_id = " + debtId);
        long payments = count("debt_payments WHERE debt_id = " + debtId);
        long audits = count("audit_events WHERE account_id = " + fx.accountId());
        assertCode(() -> disburse(fx, debtId, "10", null, null), "DEBT_CAPITAL_INCONSISTENT");
        assertCode(() -> cancelMovement(fx, debtId, movementId), "DEBT_CAPITAL_INCONSISTENT");
        assertCode(() -> pay(fx, debtId, DebtPaymentType.INSTALLMENT, "0", "100", D2), "DEBT_CAPITAL_INCONSISTENT");
        assertCode(() -> {
            currentUser.set(fx.partA());
            cancelPaymentPort.cancelDebtPayment(fx.accountId(), debtId, paymentId);
        }, "DEBT_CAPITAL_INCONSISTENT");
        assertCode(() -> cancelDebt(fx, debtId), "DEBT_CAPITAL_INCONSISTENT");
        assertThat(row("debts", debtId)).isEqualTo(debtRow);
        assertThat(count("debt_capital_movements WHERE debt_id = " + debtId)).isEqualTo(movements);
        assertThat(count("debt_payments WHERE debt_id = " + debtId)).isEqualTo(payments);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId())).isEqualTo(audits);
    }

    // ------------------------------------------------------------------------------------------ cancellation rule

    @Test
    void cancellingAnInterestOnlyDebtWithActivePaymentsIsRejectedButStandardDebtsKeepTheirBehaviour() {
        Fx fx = fixture();
        DebtResponse withPayment = createInterestOnly(fx, "30000000");
        var payment = pay(fx, withPayment.id(), DebtPaymentType.INSTALLMENT, "0", "300000", D1);
        String before = row("debts", withPayment.id());
        assertCode(() -> cancelDebt(fx, withPayment.id()), "DEBT_INTEREST_ONLY_CANCEL_WITH_ACTIVE_PAYMENTS");
        assertThat(row("debts", withPayment.id())).isEqualTo(before);
        // after cancelling the payment (no ACTIVE payments left) the debt can be cancelled
        currentUser.set(fx.partA());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), withPayment.id(), payment.payment().id());
        cancelDebt(fx, withPayment.id());
        assertThat(debt(fx, withPayment.id()).state()).isEqualTo("CANCELLED");
        assertInvariants(withPayment.id());

        DebtResponse without = createInterestOnly(fx, "10000000");
        cancelDebt(fx, without.id());
        assertThat(debt(fx, without.id()).state()).isEqualTo("CANCELLED");

        // STANDARD debt (manual with installments) with active payments: historical behaviour, cancellable
        DebtResponse standard = createScheduled(fx, "1000000", 10, "110000");
        pay(fx, standard.id(), DebtPaymentType.INSTALLMENT, "100000", "10000", D1);
        cancelDebt(fx, standard.id());
        assertThat(debt(fx, standard.id()).state()).isEqualTo("CANCELLED");
    }

    @Test
    void remainingCapitalMovementErrorCodesAreStable() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        var extra = disburse(fx, debt.id(), "20000000", null, null);
        cancelMovement(fx, debt.id(), extra.movement().id());
        assertCode(() -> cancelMovement(fx, debt.id(), extra.movement().id()), "CAPITAL_MOVEMENT_ALREADY_CANCELLED");
        long initial = jdbc.queryForObject("SELECT id FROM debt_capital_movements WHERE debt_id = ? AND movement_type = 'INITIAL_PRINCIPAL'", Long.class, debt.id());
        assertCode(() -> cancelMovement(fx, debt.id(), initial), "CAPITAL_MOVEMENT_INITIAL_NOT_CANCELLABLE");
        var second = disburse(fx, debt.id(), "20000000", null, null);
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "40000000", "0", D1);
        assertCode(() -> cancelMovement(fx, debt.id(), second.movement().id()), "CAPITAL_MOVEMENT_CANCEL_EXCEEDS_REMAINING_BALANCE");
        assertCode(() -> projectionPort.getInterestProjection(fx.accountId(), debt.id(), new java.math.BigDecimal("999999999")), "INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID");
        assertCode(() -> projectionPort.getInterestProjection(fx.accountId(), debt.id(), java.math.BigDecimal.ZERO), "INTEREST_PROJECTION_EXTRA_CAPITAL_INVALID");
    }

    // ------------------------------------------------------------------------------------------ idempotency

    @Test
    void theSameKeyAndContentReturnsTheExistingMovementWithoutCreatingAnotherOrAuditingTwice() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        RegisterCapitalMovementResponse first = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "front-key-0001");
        assertThat(first.replayed()).isFalse();
        assertThat(first.movement().idempotencyKey()).isEqualTo("front-key-0001");
        long audits = auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED");
        RegisterCapitalMovementResponse again = disburseKeyed(fx, debt.id(), "20000000.00", "Ampliación", "front-key-0001");
        assertThat(again.replayed()).isTrue();
        assertThat(again.movement().id()).isEqualTo(first.movement().id());
        assertThat(again.debt().totalAmount()).isEqualByComparingTo("50000000");
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(2);
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED")).isEqualTo(audits);
        assertInvariants(debt.id());
        // a replay still answers after the debt changed (payment) and returns the CURRENT debt
        pay(fx, debt.id(), DebtPaymentType.CAPITAL_PAYMENT, "1000000", "0", D1);
        RegisterCapitalMovementResponse later = disburseKeyed(fx, debt.id(), "20000000", "Ampliación", "front-key-0001");
        assertThat(later.replayed()).isTrue();
        assertThat(later.debt().remainingAmount()).isEqualByComparingTo("49000000");
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(2);
        // list exposes the key; the initial movement has none
        currentUser.set(fx.partA());
        List<DebtCapitalMovementResponse> list = listMovementsPort.listCapitalMovements(fx.accountId(), debt.id());
        assertThat(list).extracting(DebtCapitalMovementResponse::idempotencyKey).containsExactly(null, "front-key-0001");
    }

    @Test
    void theSameKeyWithDifferentContentIsAConflictAndNothingIsWritten() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        disburseKeyed(fx, debt.id(), "20000000", "uno", "front-key-0002");
        String debtRow = row("debts", debt.id());
        assertThatThrownBy(() -> disburseKeyed(fx, debt.id(), "20000001", "uno", "front-key-0002")).isInstanceOfSatisfying(ConflictException.class, ex -> assertThat(ex.code()).isEqualTo("CAPITAL_MOVEMENT_IDEMPOTENCY_CONFLICT"));
        assertThatThrownBy(() -> disburseKeyed(fx, debt.id(), "20000000", "dos", "front-key-0002")).isInstanceOf(ConflictException.class);
        disburse(fx, debt.id(), "20000000", D1, com.easyfinance.debts.domain.model.CapitalMovementDatePrecision.EXACT); // another intent (own unique key): normal new disbursement
        assertThat(row("debts", debt.id())).isNotEqualTo(debtRow); // the request above (own key) was a normal new disbursement
        assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id() + " AND idempotency_key = 'front-key-0002'")).isEqualTo(1);
    }

    @Test
    void theSameKeyOnAnotherDebtIsIndependentAndNoKeyKeepsTheCurrentBehaviour() {
        Fx fx = fixture();
        DebtResponse a = createInterestOnly(fx, "30000000");
        DebtResponse b = createInterestOnly(fx, "10000000");
        disburseKeyed(fx, a.id(), "5000000", null, "shared-key-01");
        RegisterCapitalMovementResponse onB = disburseKeyed(fx, b.id(), "5000000", null, "shared-key-01");
        assertThat(onB.replayed()).isFalse();
        disburse(fx, a.id(), "5000000", null, null);
        disburse(fx, a.id(), "5000000", null, null); // identical content with distinct keys (distinct intents) create two movements
        assertThat(count("debt_capital_movements WHERE debt_id = " + a.id())).isEqualTo(4);
        assertInvariants(a.id());
        assertInvariants(b.id());
    }

    @Test
    void concurrentRequestsWithTheSameKeyCreateASingleMovement() throws Exception {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        int replays = 0;
        for (int i = 0; i < 10; i++) {
            String key = "race-key-" + i + "-" + System.nanoTime();
            long before = count("debt_capital_movements WHERE debt_id = " + debt.id());
            List<Object> results = race(() -> disburseKeyed(fx, debt.id(), "1000000", "x", key), () -> disburseKeyed(fx, debt.id(), "1000000", "x", key));
            assertThat(results).noneMatch(r -> r instanceof DomainException);
            assertThat(count("debt_capital_movements WHERE debt_id = " + debt.id())).isEqualTo(before + 1);
            assertThat(results.stream().filter(r -> ((RegisterCapitalMovementResponse) r).replayed()).count()).isEqualTo(1);
            replays++;
        }
        assertThat(replays).isEqualTo(10);
        assertThat(debt(fx, debt.id()).totalAmount()).isEqualByComparingTo("40000000");
        assertThat(auditCount(fx.accountId(), "DEBT_CAPITAL_MOVEMENT_REGISTERED")).isEqualTo(11);
        assertInvariants(debt.id());
    }

    // ------------------------------------------------------------------------------------------ interest semantics

    @Test
    void expectedInterestUsesTheCurrentBalanceIsRecalculatedAndGeneratesNothing() {
        Fx fx = fixture();
        DebtResponse debt = createInterestOnly(fx, "30000000");
        long id = debt.id();
        pay(fx, id, DebtPaymentType.INSTALLMENT, "0", "300000", D1); // history: 300.000 with the 30M balance
        Snapshot before = snapshot(fx);
        long payments = count("debt_payments WHERE account_id = " + fx.accountId());
        assertThat(debt(fx, id).interest().expectedInterestPerPeriod()).isEqualByComparingTo("300000");
        // disbursement: recalculated over the new balance
        disburse(fx, id, "20000000", null, null);
        assertThat(debt(fx, id).interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        // a historical 300.000 payment with a 50M balance is accepted without warning and does not validate/invalidate anything
        var historical = pay(fx, id, DebtPaymentType.INSTALLMENT, "0", "300000", D2);
        assertThat(historical.payment().interestAmount()).isEqualByComparingTo("300000");
        assertThat(historical.debt().remainingAmount()).isEqualByComparingTo("50000000");
        assertThat(historical.debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        assertThat(historical.debt().interest().interestPaidTotal()).isEqualByComparingTo("600000");
        // capital payment and its reversal
        var capital = pay(fx, id, DebtPaymentType.CAPITAL_PAYMENT, "10000000", "0", D2);
        assertThat(capital.debt().interest().expectedInterestPerPeriod()).isEqualByComparingTo("400000");
        currentUser.set(fx.partA());
        cancelPaymentPort.cancelDebtPayment(fx.accountId(), id, capital.payment().id());
        assertThat(debt(fx, id).interest().expectedInterestPerPeriod()).isEqualByComparingTo("500000");
        // querying (get, list, projection) never generates accruals, expenses, incomes, payments or movements
        long movements = count("debt_capital_movements WHERE debt_id = " + id);
        Snapshot afterWrites = snapshot(fx);
        long paymentRows = count("debt_payments WHERE account_id = " + fx.accountId());
        for (int i = 0; i < 3; i++) {
            debt(fx, id);
            currentUser.set(fx.partA());
            listDebtsPort.listDebts(new ListDebtsQuery(fx.accountId(), null, null, null, null, null, PageQuery.of(0, 20), null));
            projectionPort.getInterestProjection(fx.accountId(), id, new java.math.BigDecimal("10000000"));
            projectionPort.getInterestProjection(fx.accountId(), id, null);
        }
        assertThat(snapshot(fx)).isEqualTo(afterWrites);
        assertThat(count("debt_payments WHERE account_id = " + fx.accountId())).isEqualTo(paymentRows);
        assertThat(count("debt_capital_movements WHERE debt_id = " + id)).isEqualTo(movements);
        assertThat(before.expenses()).isEqualTo(afterWrites.expenses()); // payments registered without createExpense generate no expenses
        assertThat(before.incomes()).isEqualTo(afterWrites.incomes());
        assertThat(payments).isLessThan(paymentRows);
    }

    // ------------------------------------------------------------------------------------------ SQL statement counts

    @Test
    void theNumberOfSqlStatementsOfTheDebtListDoesNotGrowWithTheNumberOfDebts() {
        List<Integer> counts = new ArrayList<>();
        List<List<String>> samples = new ArrayList<>();
        for (int debts : new int[]{2, 10, 30}) {
            Fx fx = fixture();
            for (int i = 0; i < debts; i++) {
                if (i % 2 == 0) {
                    DebtResponse io = createInterestOnly(fx, "10000000");
                    disburse(fx, io.id(), "1000000", null, null);
                    pay(fx, io.id(), DebtPaymentType.INSTALLMENT, "0", "100000", D1);
                } else {
                    DebtResponse std = createScheduled(fx, "1200000", 12, "110000");
                    pay(fx, std.id(), DebtPaymentType.INSTALLMENT, "50000", "10000", D1);
                }
            }
            currentUser.set(fx.partA());
            listDebtsPort.listDebts(new ListDebtsQuery(fx.accountId(), null, null, null, null, null, PageQuery.of(0, 50), null)); // warm-up
            SqlStatementRecorder.start();
            var page = listDebtsPort.listDebts(new ListDebtsQuery(fx.accountId(), null, null, null, null, null, PageQuery.of(0, 50), null));
            List<String> sql = SqlStatementRecorder.stop();
            assertThat(page.content()).hasSize(debts);
            counts.add(sql.size());
            samples.add(sql);
        }
        System.out.println("EF05 SQL statements for the debt list with 2, 10 and 30 mixed debts: " + counts);
        samples.getFirst().forEach(s -> System.out.println("EF05 list SQL: " + s.substring(0, Math.min(140, s.length()))));
        assertThat(counts.get(1)).isEqualTo(counts.get(0));
        assertThat(counts.get(2)).isEqualTo(counts.get(0));
        assertThat(counts.get(0)).isLessThanOrEqualTo(8);
    }

    @Test
    void theDebtDetailIsBounded() {
        Fx fx = fixture();
        DebtResponse io = createInterestOnly(fx, "10000000");
        disburse(fx, io.id(), "1000000", null, null);
        pay(fx, io.id(), DebtPaymentType.INSTALLMENT, "0", "100000", D1);
        DebtResponse std = createScheduled(fx, "1200000", 12, "110000");
        currentUser.set(fx.partA());
        getDebtPort.getDebt(fx.accountId(), io.id()); // warm-up
        SqlStatementRecorder.start();
        getDebtPort.getDebt(fx.accountId(), io.id());
        List<String> ioSql = SqlStatementRecorder.stop();
        SqlStatementRecorder.start();
        getDebtPort.getDebt(fx.accountId(), std.id());
        List<String> stdSql = SqlStatementRecorder.stop();
        System.out.println("EF05 SQL statements of the INTEREST_ONLY detail: " + ioSql.size() + "; of the STANDARD detail: " + stdSql.size());
        ioSql.forEach(s -> System.out.println("EF05 detail SQL: " + s.substring(0, Math.min(140, s.length()))));
        assertThat(ioSql.size()).isLessThanOrEqualTo(stdSql.size() + 1);
        assertThat(ioSql.size()).isLessThanOrEqualTo(6);
    }
}
