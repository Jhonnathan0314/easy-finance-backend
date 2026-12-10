package com.easyfinance.receivables;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Rehearsals with SYNTHETIC data shaped like family loans (nothing real is registered) plus the explicit financial invariants of EF-06. */
class ReceivablesFamilyRehearsalIT extends ReceivablesITSupport {

    private ReceivableView openLoan(Fx fx, String name, String openingCapital, String reportedOriginal, TermsSpec terms) {
        long cp = counterparty(fx, name + System.nanoTime());
        currentUser.set(fx.partA());
        return receivables.create(new CreateReceivable(fx.accountId(), key(), cp, fx.partA(), name, null, null, d(reportedOriginal), PriorRecoveryEvidence.INFERRED,
                null, DatePrecision.UNKNOWN, opening(openingCapital), terms)).receivable();
    }

    private static TermsSpec fixedAmount(String amount, InterestPolicy policy, LocalDate effective, DatePrecision precision, TermsScope scope) {
        return new TermsSpec(scope, ScheduleKind.FIXED_AMOUNT, null, d(amount), Periodicity.MONTHLY, policy, null, effective, precision, "Acuerdo familiar", null, null);
    }

    private long cashTables(Fx fx) {
        return count("expenses WHERE account_id = " + fx.accountId()) + count("incomes WHERE account_id = " + fx.accountId())
                + count("budget_impacts WHERE account_id = " + fx.accountId());
    }

    @Test
    void caseA_loanWithInterest_installmentsAreNotAssumedToAmortizeCapitalOnly() {
        Fx fx = fixture();
        long cashBefore = cashTables(fx);
        var loan = openLoan(fx, "Caso A ", "3517000.00", "4690000.00", fixedAmount("450000.00", InterestPolicy.UNKNOWN, null, DatePrecision.UNKNOWN, TermsScope.ORIGINAL));
        // the historical difference is informational; it is NOT reconstructed into movements or installments
        assertThat(loan.amounts().priorRecoveryInferred().amount()).isEqualByComparingTo("1173000");
        assertThat(loan.amounts().priorRecoveryInferred().informational()).isTrue();
        assertThat(loan.amounts().outstandingPrincipal()).isEqualByComparingTo("3517000");
        assertThat(count("receivable_movements WHERE receivable_id = " + loan.id())).isEqualTo(1);
        assertThat(loan.currentTerms().installmentAmount()).isEqualByComparingTo("450000");
        // the agreed 450,000 is split by what was actually received each time: it is never assumed to be all capital
        register(fx, loan.id(), collection("330000.00", "120000.00", day("2025-01-10"), DatePrecision.EXACT));
        register(fx, loan.id(), collection("450000.00", "0.00", day("2025-02-10"), DatePrecision.EXACT));
        var third = register(fx, loan.id(), collection("0.00", "450000.00", day("2025-03-10"), DatePrecision.EXACT)).receivable();
        assertThat(third.amounts().recoveredPrincipalRegistered()).isEqualByComparingTo("780000");
        assertThat(third.amounts().interestCollectedRegistered()).isEqualByComparingTo("570000");
        assertThat(third.amounts().outstandingPrincipal()).isEqualByComparingTo("2737000");     // 3,517,000 - 780,000
        assertThat(third.amounts().priorRecoveryInferred().amount()).isEqualByComparingTo("1173000");   // still informational and unchanged
        // the agreed installment never created anything by itself
        assertThat(count("receivable_movements WHERE receivable_id = " + loan.id())).isEqualTo(4);
        assertThat(cashTables(fx)).isEqualTo(cashBefore);
        assertInvariants(loan.id());
    }

    @Test
    void caseB_changedTermsLeaveCollectedHistoryUntouched_andExtraCapitalPaymentsAreRegistered() {
        Fx fx = fixture();
        var loan = openLoan(fx, "Caso B ", "3240000.00", "5000000.00", fixedAmount("280000.00", InterestPolicy.UNKNOWN, null, DatePrecision.UNKNOWN, TermsScope.ORIGINAL));
        register(fx, loan.id(), collection("250000.00", "30000.00", day("2025-01-15"), DatePrecision.EXACT));
        register(fx, loan.id(), collection("260000.00", "20000.00", day("2025-02-15"), DatePrecision.EXACT));
        String historyBefore = movementsSignature(fx, loan.id());
        var before = get(fx, loan.id());
        assertThat(before.amounts().interestCollectedRegistered()).isEqualByComparingTo("50000");

        // future interest is forgiven from June: only the (future) terms change
        currentUser.set(fx.partA());
        var amend = terms.register(new RegisterTerms(fx.accountId(), loan.id(), key(),
                fixedAmount("280000.00", InterestPolicy.FORGIVEN_FUTURE, day("2025-06-01"), DatePrecision.EXACT, TermsScope.AMENDMENT))).terms();
        var after = get(fx, loan.id());
        assertThat(after.currentTerms().id()).isEqualTo(amend.id());
        assertThat(after.currentTerms().interestPolicy()).isEqualTo(InterestPolicy.FORGIVEN_FUTURE);
        assertThat(after.originalTerms().interestPolicy()).isEqualTo(InterestPolicy.UNKNOWN);                    // history of terms intact
        assertThat(movementsSignature(fx, loan.id())).isEqualTo(historyBefore);                                  // movements untouched, byte for byte
        assertThat(after.amounts().interestCollectedRegistered()).isEqualByComparingTo("50000");                 // collected interest unchanged
        assertThat(after.amounts().outstandingPrincipal()).isEqualByComparingTo(before.amounts().outstandingPrincipal());
        assertThat(after.ledgerRevision()).isEqualTo(before.ledgerRevision());                                   // terms never touch the ledger
        // extra capital-only payments (interest 0 explicitly) after the amendment
        var extra = register(fx, loan.id(), collection("500000.00", "0.00", day("2025-06-20"), DatePrecision.EXACT)).receivable();
        assertThat(extra.amounts().outstandingPrincipal()).isEqualByComparingTo("2230000");        // 3,240,000 - 250,000 - 260,000 - 500,000
        assertThat(extra.amounts().interestCollectedRegistered()).isEqualByComparingTo("50000");
        assertInvariants(loan.id());
    }

    @Test
    void caseC_partialCapitalOnlyInterestOnlyCombinedSettlementThenCancelAndReplace() {
        Fx fx = fixture();
        var loan = openLoan(fx, "Caso C ", "1000000.00", "1000000.00", null);
        assertThat(loan.amounts().priorRecoveryInferred()).isNull();                                // reported = opening: no prior recovery to show
        var partial = register(fx, loan.id(), collection("300000.00", "20000.00", day("2025-01-10"), DatePrecision.EXACT));
        var capitalOnly = register(fx, loan.id(), collection("100000.00", "0.00", day("2025-02-10"), DatePrecision.EXACT));
        var interestOnly = register(fx, loan.id(), collection("0.00", "15000.00", day("2025-03-10"), DatePrecision.EXACT));
        assertThat(interestOnly.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("600000");      // interest never reduces capital
        var combined = register(fx, loan.id(), collection("200000.00", "5000.00", day("2025-04-10"), DatePrecision.EXACT));
        assertThat(combined.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("400000");
        assertCode(() -> register(fx, loan.id(), collection("400000.01", "0.00", day("2025-05-10"), DatePrecision.EXACT)), "COLLECTION_EXCEEDS_OUTSTANDING");
        var settled = register(fx, loan.id(), collection("400000.00", "0.00", day("2025-05-10"), DatePrecision.EXACT));
        assertThat(settled.receivable().state()).isEqualTo(ReceivableState.PAID);
        assertThat(settled.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("0");
        assertThat(settled.receivable().amounts().interestCollectedRegistered()).isEqualByComparingTo("40000");
        // late interest after settlement does not reopen capital
        assertThat(register(fx, loan.id(), collection("0.00", "1000.00", day("2025-06-10"), DatePrecision.EXACT)).receivable().state()).isEqualTo(ReceivableState.PAID);
        // cancelling a collection reopens the balance; replacing one keeps a single effect
        currentUser.set(fx.partA());
        var reopened = movements.cancel(new CancelMovement(fx.accountId(), loan.id(), settled.movement().id(), key(), "Cobro duplicado"));
        assertThat(reopened.receivable().state()).isEqualTo(ReceivableState.ACTIVE);
        assertThat(reopened.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("400000");
        var replaced = movements.replace(new ReplaceMovement(fx.accountId(), loan.id(), capitalOnly.movement().id(), key(),
                collection("150000.00", "0.00", day("2025-02-10"), DatePrecision.EXACT), "Monto real recibido", null));
        assertThat(replaced.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("350000");   // only the NEW amount counts, not both
        assertThat(replaced.receivable().amounts().recoveredPrincipalRegistered()).isEqualByComparingTo("650000");
        assertInvariants(loan.id());
        assertThat(partial.movement().id()).isNotNull();
    }

    @Test
    void financialInvariantsOfTheModel() {
        Fx fx = fixture();
        long cashBefore = cashTables(fx);
        var loan = openLoan(fx, "Invariantes ", "1000000.00", "1000000.00",
                new TermsSpec(TermsScope.ORIGINAL, ScheduleKind.FIXED_AMOUNT, null, d("100000.00"), Periodicity.MONTHLY, InterestPolicy.STATED_RATE, d("0.02"), day("2025-01-01"), DatePrecision.EXACT,
                        "Acuerdo familiar", null, null));
        // expected interest (a stated rate) is not collected interest: no movement, no total, nothing in the summary
        assertThat(loan.amounts().interestCollectedRegistered()).isEqualByComparingTo("0");
        assertThat(summaries.summary(fx.accountId(), null, null).current().totals().interestCollectedRegistered()).isEqualByComparingTo("0");
        // a disbursement (new capital lent) is an asset, never a consumption expense; a collection of capital is not income
        register(fx, loan.id(), new MovementSpec(MovementType.DISBURSEMENT, d("200000.00"), null, day("2025-02-01"), DatePrecision.EXACT, CashEffect.CASH_OUTFLOW, null, fx.pmDebit(), fx.partA(), null));
        register(fx, loan.id(), cashCollection(fx, "100000.00", "8000.00", day("2025-03-01")));
        assertThat(cashTables(fx)).as("no expense, income or budget impact is ever created by this module").isEqualTo(cashBefore);
        // capital recovered and interest received are different figures; outstanding receivables are not liquidity
        var view = get(fx, loan.id());
        assertThat(view.amounts().recoveredPrincipalRegistered()).isEqualByComparingTo("100000");
        assertThat(view.amounts().interestCollectedRegistered()).isEqualByComparingTo("8000");
        assertThat(view.amounts().outstandingPrincipal()).isEqualByComparingTo("1100000");
        var summary = summaries.summary(fx.accountId(), day("2025-01-01"), day("2025-12-31"));
        assertThat(summary.current().notLiquidity()).isTrue();
        assertThat(summary.periodMovements().includedInGeneralCashflow()).isFalse();
        // real cash effects are recorded for EF-09 but flagged as NOT in the general cash flow yet
        var movementsList = movements.list(fx.accountId(), loan.id());
        assertThat(movementsList).filteredOn(m -> m.cashEffect() != CashEffect.NONE).hasSize(2).allSatisfy(m -> assertThat(m.cashIncludedInGeneralCashflow()).isFalse());
        assertThat(movementsList).filteredOn(m -> m.type() == MovementType.OPENING_BALANCE).allSatisfy(m -> assertThat(m.cashEffect()).isEqualTo(CashEffect.NONE));
        // terms never alter history; a replacement leaves exactly one ACTIVE effect; cancellations keep their trace
        String history = movementsSignature(fx, loan.id());
        currentUser.set(fx.partA());
        terms.register(new RegisterTerms(fx.accountId(), loan.id(), key(), fixedAmount("90000.00", InterestPolicy.NONE, day("2025-04-01"), DatePrecision.EXACT, TermsScope.AMENDMENT)));
        assertThat(movementsSignature(fx, loan.id())).isEqualTo(history);
        var target = movementsList.stream().filter(m -> m.type() == MovementType.COLLECTION).findFirst().orElseThrow();
        var replaced = movements.replace(new ReplaceMovement(fx.accountId(), loan.id(), target.id(), key(), cashCollection(fx, "50000.00", "8000.00", day("2025-03-01")), "Monto real recibido", null));
        assertThat(count("receivable_movements WHERE receivable_id = " + loan.id() + " AND movement_type = 'COLLECTION' AND status = 'ACTIVE'")).isEqualTo(1);
        assertThat(replaced.receivable().amounts().recoveredPrincipalRegistered()).isEqualByComparingTo("50000");
        var cancelled = movements.cancel(new CancelMovement(fx.accountId(), loan.id(), replaced.movement().id(), key(), "Cobro no recibido"));
        assertThat(cancelled.movement().status()).isEqualTo(MovementStatus.CANCELLED);
        assertThat(count("receivable_movements WHERE receivable_id = " + loan.id() + " AND movement_type = 'COLLECTION'")).isEqualTo(2);      // both rows are kept
        var trace = jdbc.queryForMap("SELECT cancel_kind, cancel_reason, cancelled_by FROM receivable_movements WHERE id = ?", replaced.movement().id());
        assertThat(trace.get("cancel_reason")).isEqualTo("Cobro no recibido");
        assertThat(trace.get("cancelled_by")).isNotNull();
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_MOVEMENT_CANCELLED")).isEqualTo(1);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_MOVEMENT_REPLACED")).isEqualTo(1);
        assertThat(cashTables(fx)).isEqualTo(cashBefore);
        assertInvariants(loan.id());
    }

    @Test
    void datesKeepTheirPrecisionAndNothingIsInventedOrRewritten() {
        Fx fx = fixture();
        var loan = openLoan(fx, "Fechas ", "1000000.00", "1000000.00", null);
        currentUser.set(fx.partA());
        var unknown = register(fx, loan.id(), collection("1000.00", "0.00", null, DatePrecision.UNKNOWN)).movement();
        var month = register(fx, loan.id(), collection("1000.00", "0.00", day("2025-03-17"), DatePrecision.MONTH)).movement();
        var year = register(fx, loan.id(), collection("1000.00", "0.00", day("2024-08-09"), DatePrecision.YEAR)).movement();
        assertThat(unknown.date().precision()).isEqualTo(DatePrecision.UNKNOWN);
        assertThat(unknown.date().date()).isNull();                                                   // an unknown date is never turned into an exact one
        assertThat(month.date().precision()).isEqualTo(DatePrecision.MONTH);
        assertThat(month.date().date()).isEqualTo(day("2025-03-01"));
        assertThat(year.date().precision()).isEqualTo(DatePrecision.YEAR);
        assertThat(year.date().date()).isEqualTo(day("2024-01-01"));
        // operating on other movements never rewrites these dates, and no interest appears out of thin air
        String datesBefore = jdbc.queryForList("SELECT id, movement_date, date_precision FROM receivable_movements WHERE receivable_id = ? ORDER BY id", loan.id()).toString();
        movements.cancel(new CancelMovement(fx.accountId(), loan.id(), unknown.id(), key(), "Registrado por error"));
        register(fx, loan.id(), collection("500.00", "0.00", day("2025-04-04"), DatePrecision.EXACT));
        List<String> datesAfter = jdbc.queryForList("SELECT id || ':' || movement_date || ':' || date_precision FROM receivable_movements WHERE id IN (?, ?) ORDER BY id", String.class, month.id(), year.id());
        assertThat(datesBefore).contains(month.id() + ", movement_date=2025-03-01, date_precision=MONTH");
        assertThat(datesAfter).containsExactly(month.id() + ":2025-03-01:MONTH", year.id() + ":2024-01-01:YEAR");
        assertThat(get(fx, loan.id()).amounts().interestCollectedRegistered()).isEqualByComparingTo("0");
        // a provable contradiction still blocks, an unprovable one only warns (approved treatment)
        var dated = createReceivable(fx, counterparty(fx, "Cronología " + System.nanoTime()), "C", disbursement("1000.00", day("2025-06-01"), DatePrecision.EXACT));
        assertCode(() -> register(fx, dated.id(), collection("500.00", "0.00", day("2025-05-01"), DatePrecision.EXACT)), "RECEIVABLE_CHRONOLOGY_NEGATIVE_BALANCE");
        var vague = createReceivable(fx, counterparty(fx, "Vaga " + System.nanoTime()), "V", disbursement("1000.00", day("2025-06-01"), DatePrecision.MONTH));
        assertThat(register(fx, vague.id(), collection("500.00", "0.00", day("2025-06-10"), DatePrecision.EXACT)).warnings()).containsExactly("CHRONOLOGY_INCONCLUSIVE");
    }

    private String movementsSignature(Fx fx, long receivableId) {
        return jdbc.queryForList("SELECT id, movement_type, capital_amount, interest_amount, movement_date, date_precision, cash_effect, cash_none_reason, status, notes, created_at "
                + "FROM receivable_movements WHERE receivable_id = ? ORDER BY id", receivableId).toString();
    }
}
