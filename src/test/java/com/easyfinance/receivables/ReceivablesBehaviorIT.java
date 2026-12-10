package com.easyfinance.receivables;

import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.*;
import com.easyfinance.shared.domain.DomainException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceivablesBehaviorIT extends ReceivablesITSupport {

    @Autowired AnalyticsQueryPort analytics;

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Bogota"));

    private static TermsSpec terms(TermsScope scope, InterestPolicy policy, LocalDate date, DatePrecision precision, Long replaces) {
        return new TermsSpec(scope, ScheduleKind.UNSPECIFIED, null, null, null, policy, null, date, precision, "Acuerdo verbal", null, replaces);
    }

    private TermsResult registerTerms(Fx fx, long receivableId, TermsSpec spec) {
        currentUser.set(fx.partA());
        return terms.register(new RegisterTerms(fx.accountId(), receivableId, key(), spec));
    }

    private ReceivableView newReceivable(Fx fx) {
        return createReceivable(fx, counterparty(fx, "T" + System.nanoTime()), "R", opening("1000000.00"));
    }

    // ------------------------------------------------------------------------------------------ dates and chronology

    @Test
    void futureDatesAreRejectedForExactMonthAndYear() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        assertCode(() -> register(fx, r.id(), collection("1.00", "0.00", TODAY.plusDays(1), DatePrecision.EXACT)), "MOVEMENT_DATE_FUTURE");
        assertCode(() -> register(fx, r.id(), collection("1.00", "0.00", TODAY.plusMonths(1).withDayOfMonth(1), DatePrecision.MONTH)), "MOVEMENT_DATE_FUTURE");
        assertCode(() -> register(fx, r.id(), collection("1.00", "0.00", LocalDate.of(TODAY.getYear() + 1, 1, 1), DatePrecision.YEAR)), "MOVEMENT_DATE_FUTURE");
        register(fx, r.id(), collection("1.00", "0.00", TODAY, DatePrecision.EXACT));                                       // today is fine
        register(fx, r.id(), collection("1.00", "0.00", TODAY.withDayOfMonth(1), DatePrecision.MONTH));                   // current month is fine
        register(fx, r.id(), collection("1.00", "0.00", LocalDate.of(TODAY.getYear(), 1, 1), DatePrecision.YEAR));        // current year is fine
        assertInvariants(r.id());
    }

    @Test
    void chronologyBlocksOnlyWhenProvable() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Cronología");
        var exact = createReceivable(fx, cp, "Exacta", disbursement("1000.00", day("2025-03-01"), DatePrecision.EXACT));
        assertCode(() -> register(fx, exact.id(), collection("500.00", "0.00", day("2025-02-01"), DatePrecision.EXACT)), "RECEIVABLE_CHRONOLOGY_NEGATIVE_BALANCE");
        assertThat(count("receivable_movements WHERE receivable_id = " + exact.id())).isEqualTo(1);

        var partial = createReceivable(fx, cp, "Parcial", disbursement("1000.00", day("2025-02-01"), DatePrecision.MONTH));
        var res = register(fx, partial.id(), collection("500.00", "0.00", day("2025-02-10"), DatePrecision.EXACT));
        assertThat(res.warnings()).contains("CHRONOLOGY_INCONCLUSIVE");

        var unknown = createReceivable(fx, cp, "Sin fecha", disbursement("1000.00", null, DatePrecision.UNKNOWN));
        // an unknown disbursement date proves nothing: the operation is accepted, with an inconclusive warning only
        assertThat(register(fx, unknown.id(), collection("500.00", "0.00", day("2025-02-10"), DatePrecision.EXACT)).warnings()).containsExactly("CHRONOLOGY_INCONCLUSIVE");
        var unknownOpening = createReceivable(fx, cp, "Apertura sin fecha", opening("1000.00"));
        assertThat(register(fx, unknownOpening.id(), collection("500.00", "0.00", day("2025-02-10"), DatePrecision.EXACT)).warnings()).isEmpty();
    }

    @Test
    void finalBalanceNeverGoesNegative() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        assertCode(() -> register(fx, r.id(), collection("1000000.01", "0.00", null, DatePrecision.UNKNOWN)), "COLLECTION_EXCEEDS_OUTSTANDING");
    }

    // ------------------------------------------------------------------------------------------ cash rules

    @Test
    void cashRules() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        LocalDate d = day("2025-05-05");
        currentUser.set(fx.partA());
        java.util.function.Function<MovementSpec, Runnable> reg = s -> () -> movements.register(new RegisterMovement(fx.accountId(), r.id(), key(), s, null));
        MovementSpec noCashEffect = new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, null, null, null, null, null);
        assertCode(reg.apply(noCashEffect), "CASH_EFFECT_REQUIRED");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.NONE, null, null, null, null)), "CASH_NONE_REASON_REQUIRED");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.NONE, CashNoneReason.NON_CASH, null, null, null)), "CASH_NONE_NOTES_REQUIRED");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.NONE, CashNoneReason.ALREADY_RECORDED_ELSEWHERE, null, null, "sin referencia alguna")),
                "CASH_REFERENCE_REQUIRED");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_OUTFLOW, null, fx.pmDebit(), fx.partA(), null)), "CASH_EFFECT_INVALID_FOR_TYPE");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), null, DatePrecision.UNKNOWN, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null)), "CASH_EFFECT_REQUIRES_EXACT_DATE");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, null, fx.partA(), null)), "CASH_EFFECT_REQUIRES_PAYMENT_METHOD");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), null, null)), "CASH_EFFECT_REQUIRES_PARTICIPANT");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.otherPm(), fx.partA(), null)), "PAYMENT_METHOD_NOT_ACTIVE");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.otherPart(), null)), "PARTICIPANT_NOT_ACTIVE");
        assertCode(reg.apply(new MovementSpec(MovementType.OPENING_BALANCE, d("1"), null, null, DatePrecision.UNKNOWN, null, null, null, null, null)), "MOVEMENT_TYPE_INVALID");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1.005"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null)), "AMOUNT_SCALE_INVALID");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("0"), d("0"), d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null)), "COLLECTION_AMOUNTS_INVALID");
        assertCode(reg.apply(new MovementSpec(MovementType.COLLECTION, d("1"), null, d, DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null)), "COLLECTION_AMOUNTS_REQUIRED");
        // valid real cash and valid NONE with reference
        var cash = register(fx, r.id(), cashCollection(fx, "100.00", "5.00", d));
        assertThat(cash.movement().cashEffect()).isEqualTo(CashEffect.CASH_INFLOW);
        assertThat(cash.movement().cashIncludedInGeneralCashflow()).isFalse();
        register(fx, r.id(), new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), d, DatePrecision.EXACT, CashEffect.NONE, CashNoneReason.ALREADY_RECORDED_ELSEWHERE, null, null, null,
                CashReferenceKind.EXTERNAL_DOCUMENT, null, "Transferencia Bancolombia abril"));
        assertInvariants(r.id());
    }

    private MovementSpec alreadyRecorded(CashReferenceKind kind, Long id, String text) {
        return new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), day("2025-05-05"), DatePrecision.EXACT, CashEffect.NONE, CashNoneReason.ALREADY_RECORDED_ELSEWHERE,
                null, null, null, kind, id, text);
    }

    @Test
    void alreadyRecordedElsewhereCarriesAnExplicitCheckedOrDeclaredReference() {
        Fx fx = fixture();
        Fx other = fixture();
        var r = newReceivable(fx);
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Ing", "ing", "INCOME", "ACTIVE");
        long income = jdbc.queryForObject("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, fx.accountId(), cat, fx.partA(), "Cobro ya registrado", 1, "COP", LocalDate.of(2025, 5, 5), "ACTIVE");
        long otherCat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, other.accountId(), "Ing", "ing", "INCOME", "ACTIVE");
        long foreignIncome = jdbc.queryForObject("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, other.accountId(), otherCat, other.partA(), "Otro", 1, "COP", LocalDate.of(2025, 5, 5), "ACTIVE");
        long incomesBefore = count("incomes"), expensesBefore = count("expenses");
        // no reference / arbitrary string with digits is not a reference
        assertCode(() -> register(fx, r.id(), alreadyRecorded(null, null, null)), "CASH_REFERENCE_REQUIRED");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EXTERNAL_DOCUMENT, null, "1234")), "CASH_REFERENCE_INVALID");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EXTERNAL_DOCUMENT, null, null)), "CASH_REFERENCE_INVALID");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EXTERNAL_DOCUMENT, 5L, "Recibo de caja")), "CASH_REFERENCE_INVALID");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_INCOME, null, null)), "CASH_REFERENCE_INVALID");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_INCOME, income, "texto")), "CASH_REFERENCE_INVALID");
        // Easy Finance reference: must exist in THIS account (and nothing is reconciled)
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_INCOME, 987_654_321L, null)), "CASH_REFERENCE_NOT_FOUND");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_INCOME, foreignIncome, null)), "CASH_REFERENCE_NOT_FOUND");
        assertCode(() -> register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_EXPENSE, income, null)), "CASH_REFERENCE_NOT_FOUND");   // an income id is not an expense id
        var ok = register(fx, r.id(), alreadyRecorded(CashReferenceKind.EF_INCOME, income, null));
        assertThat(ok.movement().cashReferenceKind()).isEqualTo(CashReferenceKind.EF_INCOME);
        assertThat(ok.movement().cashReferenceId()).isEqualTo(income);
        var ext = register(fx, r.id(), alreadyRecorded(CashReferenceKind.EXTERNAL_DOCUMENT, null, "  Recibo de caja 45, hermana  "));
        assertThat(ext.movement().cashReferenceText()).isEqualTo("Recibo de caja 45, hermana");
        // a reference on anything else is rejected
        MovementSpec nonCash = new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), day("2025-05-05"), DatePrecision.EXACT, CashEffect.NONE, CashNoneReason.NON_CASH, null, null,
                "compensado en especie", CashReferenceKind.EXTERNAL_DOCUMENT, null, "Recibo de caja");
        assertCode(() -> register(fx, r.id(), nonCash), "CASH_REFERENCE_NOT_ALLOWED");
        assertCode(() -> register(fx, r.id(), cashCollectionWithReference(fx)), "CASH_REFERENCE_NOT_ALLOWED");
        // the reference is part of the previewed content and nothing is created in the cash tables
        currentUser.set(fx.partA());
        String h1 = movements.preview(new PreviewMovement(fx.accountId(), r.id(), null, alreadyRecorded(CashReferenceKind.EF_INCOME, income, null), null)).previewHash();
        String h2 = movements.preview(new PreviewMovement(fx.accountId(), r.id(), null, alreadyRecorded(CashReferenceKind.EXTERNAL_DOCUMENT, null, "Recibo de caja"), null)).previewHash();
        assertThat(h1).isNotEqualTo(h2);
        assertThat(count("incomes")).isEqualTo(incomesBefore);
        assertThat(count("expenses")).isEqualTo(expensesBefore);
        assertInvariants(r.id());
    }

    private MovementSpec cashCollectionWithReference(Fx fx) {
        return new MovementSpec(MovementType.COLLECTION, d("1"), d("0"), day("2025-05-05"), DatePrecision.EXACT, CashEffect.CASH_INFLOW, null, fx.pmDebit(), fx.partA(), null,
                CashReferenceKind.EXTERNAL_DOCUMENT, null, "Recibo de caja");
    }

    @Test
    void openingBalanceNeverHasCashEffectAndSeparatesCapitalAndInterest() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Apertura");
        currentUser.set(fx.partA());
        var bad = new MovementSpec(MovementType.OPENING_BALANCE, d("100"), null, null, DatePrecision.UNKNOWN, CashEffect.CASH_OUTFLOW, null, fx.pmDebit(), fx.partA(), null);
        assertCode(() -> createReceivable(fx, cp, "X", bad), "CASH_EFFECT_INVALID_FOR_TYPE");
        var r = createReceivable(fx, cp, "Y", opening("100.00"));
        assertThat(jdbc.queryForObject("SELECT cash_effect FROM receivable_movements WHERE receivable_id = ?", String.class, r.id())).isEqualTo("NONE");
        var withInterest = register(fx, r.id(), collection("40.00", "7.00", day("2025-01-01"), DatePrecision.EXACT));
        assertThat(withInterest.receivable().amounts().recoveredPrincipalRegistered()).isEqualByComparingTo("40");
        assertThat(withInterest.receivable().amounts().interestCollectedRegistered()).isEqualByComparingTo("7");
        assertThat(withInterest.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("60");
    }

    // ------------------------------------------------------------------------------------------ cancel / reopen / cancel receivable

    @Test
    void cancelReopensAndOriginMovementIsProtected() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        var c = register(fx, r.id(), collection("1000000.00", "0.00", null, DatePrecision.UNKNOWN));
        assertThat(c.receivable().state()).isEqualTo(ReceivableState.PAID);
        currentUser.set(fx.partA());
        var reopened = movements.cancel(new CancelMovement(fx.accountId(), r.id(), c.movement().id(), key(), "Error de captura"));
        assertThat(reopened.receivable().state()).isEqualTo(ReceivableState.ACTIVE);
        assertThat(reopened.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("1000000");
        assertCode(() -> movements.cancel(new CancelMovement(fx.accountId(), r.id(), c.movement().id(), key(), "Otra vez")), "MOVEMENT_ALREADY_CANCELLED");
        long openingId = jdbc.queryForObject("SELECT id FROM receivable_movements WHERE receivable_id = ? AND movement_type = 'OPENING_BALANCE'", Long.class, r.id());
        assertCode(() -> movements.cancel(new CancelMovement(fx.accountId(), r.id(), openingId, key(), "Quitar origen")), "RECEIVABLE_REQUIRES_ORIGIN_MOVEMENT");
        assertCode(() -> movements.cancel(new CancelMovement(fx.accountId(), r.id(), openingId, key(), "abc")), "REASON_REQUIRED");
        assertInvariants(r.id());
    }

    @Test
    void cancelReceivableCascadesAndIsTerminal() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        var c = register(fx, r.id(), collection("10.00", "0.00", null, DatePrecision.UNKNOWN));
        currentUser.set(fx.partA());
        assertCode(() -> receivables.cancel(new CancelReceivable(fx.accountId(), r.id(), key(), "Ya no aplica")), "RECEIVABLE_HAS_ACTIVE_COLLECTIONS");
        movements.cancel(new CancelMovement(fx.accountId(), r.id(), c.movement().id(), key(), "Error de captura"));
        var cancelled = receivables.cancel(new CancelReceivable(fx.accountId(), r.id(), key(), "Ya no aplica")).receivable();
        assertThat(cancelled.state()).isEqualTo(ReceivableState.CANCELLED);
        assertThat(cancelled.amounts().outstandingPrincipal()).isEqualByComparingTo("0");
        assertThat(count("receivable_movements WHERE receivable_id = " + r.id() + " AND status = 'ACTIVE'")).isZero();
        assertThat(count("receivable_movements WHERE receivable_id = " + r.id() + " AND cancel_kind = 'RECEIVABLE'")).isEqualTo(1);
        assertCode(() -> receivables.cancel(new CancelReceivable(fx.accountId(), r.id(), key(), "Ya no aplica")), "RECEIVABLE_ALREADY_CANCELLED");
        assertCode(() -> register(fx, r.id(), collection("1.00", "0.00", null, DatePrecision.UNKNOWN)), "RECEIVABLE_CANCELLED");
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_CANCELLED")).isEqualTo(1);
        assertInvariants(r.id());
    }

    // ------------------------------------------------------------------------------------------ preview / replace

    @Test
    void previewHashDetectsStaleStateAndOtherTargets() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Preview");
        var a = createReceivable(fx, cp, "A", opening("1000.00"));
        var b = createReceivable(fx, cp, "B", opening("1000.00"));
        MovementSpec spec = collection("100.00", "0.00", day("2025-02-01"), DatePrecision.EXACT);
        currentUser.set(fx.partA());
        var preview = movements.preview(new PreviewMovement(fx.accountId(), a.id(), null, spec, null));
        assertThat(preview.valid()).isTrue();
        assertThat(preview.resultingOutstandingPrincipal()).isEqualByComparingTo("900");
        // the hash of A does not confirm on B
        assertCode(() -> movements.register(new RegisterMovement(fx.accountId(), b.id(), key(), spec, preview.previewHash())), "RECEIVABLE_PREVIEW_STALE");
        // a different content does not confirm
        assertCode(() -> movements.register(new RegisterMovement(fx.accountId(), a.id(), key(), collection("101.00", "0.00", day("2025-02-01"), DatePrecision.EXACT), preview.previewHash())),
                "RECEIVABLE_PREVIEW_STALE");
        // a concurrent balance change makes it stale
        movements.register(new RegisterMovement(fx.accountId(), a.id(), key(), collection("5.00", "0.00", day("2025-02-02"), DatePrecision.EXACT), null));
        assertCode(() -> movements.register(new RegisterMovement(fx.accountId(), a.id(), key(), spec, preview.previewHash())), "RECEIVABLE_PREVIEW_STALE");
        // a fresh preview confirms
        var fresh = movements.preview(new PreviewMovement(fx.accountId(), a.id(), null, spec, null));
        assertThat(movements.register(new RegisterMovement(fx.accountId(), a.id(), key(), spec, fresh.previewHash())).movement().status()).isEqualTo(MovementStatus.ACTIVE);
        assertInvariants(a.id());
        assertInvariants(b.id());
    }

    @Test
    void idempotentRetryStillReplaysAfterTheBalanceChanged() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        currentUser.set(fx.partA());
        MovementSpec spec = collection("100.00", "0.00", day("2025-02-01"), DatePrecision.EXACT);
        String hash = movements.preview(new PreviewMovement(fx.accountId(), r.id(), null, spec, null)).previewHash();
        String k = key();
        var first = movements.register(new RegisterMovement(fx.accountId(), r.id(), k, spec, hash));
        register(fx, r.id(), collection("7.00", "0.00", day("2025-02-05"), DatePrecision.EXACT));      // balance changed; the original hash is now stale
        var retry = movements.register(new RegisterMovement(fx.accountId(), r.id(), k, spec, hash));
        assertThat(retry.replayed()).isTrue();
        assertThat(retry.movement().id()).isEqualTo(first.movement().id());
        assertThat(count("receivable_movements WHERE receivable_id = " + r.id() + " AND movement_type = 'COLLECTION'")).isEqualTo(2);
    }

    @Test
    void replacePreviewAndOpeningReplacementAfterCollections() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        register(fx, r.id(), collection("300000.00", "0.00", null, DatePrecision.UNKNOWN));
        register(fx, r.id(), collection("400000.00", "0.00", null, DatePrecision.UNKNOWN));
        long openingId = jdbc.queryForObject("SELECT id FROM receivable_movements WHERE receivable_id = ? AND movement_type = 'OPENING_BALANCE'", Long.class, r.id());
        currentUser.set(fx.partA());
        // replacing the opening with less than what was collected is rejected, both in the preview and on confirmation
        MovementSpec tooLow = openingDated("600000.00", null, DatePrecision.UNKNOWN);
        assertCode(() -> movements.preview(new PreviewMovement(fx.accountId(), r.id(), openingId, tooLow, "Corrección de monto")), "MOVEMENT_REPLACE_WOULD_MAKE_BALANCE_NEGATIVE");
        assertCode(() -> movements.replace(new ReplaceMovement(fx.accountId(), r.id(), openingId, key(), tooLow, "Corrección de monto", null)), "MOVEMENT_REPLACE_WOULD_MAKE_BALANCE_NEGATIVE");
        assertInvariants(r.id());
        // a valid one previews, and its hash binds the target, the reason and the content
        MovementSpec ok = openingDated("900000.00", null, DatePrecision.UNKNOWN);
        var preview = movements.preview(new PreviewMovement(fx.accountId(), r.id(), openingId, ok, "Corrección de monto"));
        assertThat(preview.resultingOutstandingPrincipal()).isEqualByComparingTo("200000");
        assertCode(() -> movements.replace(new ReplaceMovement(fx.accountId(), r.id(), openingId, key(), ok, "Otro motivo distinto", preview.previewHash())), "RECEIVABLE_PREVIEW_STALE");
        long collectionId = jdbc.queryForObject("SELECT MIN(id) FROM receivable_movements WHERE receivable_id = ? AND movement_type = 'COLLECTION'", Long.class, r.id());
        assertCode(() -> movements.replace(new ReplaceMovement(fx.accountId(), r.id(), collectionId, key(), ok, "Corrección de monto", null)), "MOVEMENT_TYPE_INVALID");   // a replacement keeps the type
        var done = movements.replace(new ReplaceMovement(fx.accountId(), r.id(), openingId, key(), ok, "Corrección de monto", preview.previewHash()));
        assertThat(done.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("200000");
        assertThat(done.movement().replacesMovementId()).isEqualTo(openingId);
        assertThat(done.replaced().cancelKind()).isEqualTo(CancelKind.REPLACE);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_MOVEMENT_REPLACED")).isEqualTo(1);
        assertInvariants(r.id());
    }

    @Test
    void previewHashIsNotAuthorization() {
        Fx fx = fixture();
        Fx stranger = fixture();
        var r = newReceivable(fx);
        MovementSpec spec = collection("100.00", "0.00", day("2025-02-01"), DatePrecision.EXACT);
        currentUser.set(fx.partA());
        String hash = movements.preview(new PreviewMovement(fx.accountId(), r.id(), null, spec, null)).previewHash();
        currentUser.set(stranger.partA());
        assertThatThrownBy(() -> movements.register(new RegisterMovement(fx.accountId(), r.id(), key(), spec, hash))).isInstanceOf(DomainException.class);
        assertThat(count("receivable_movements WHERE receivable_id = " + r.id())).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ atomic audit

    @Test
    void auditFailureRollsBackEverythingIncludingTheIdempotencyKey() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        long movementsBefore = count("receivable_movements WHERE receivable_id = " + r.id());
        long keysBefore = count("receivable_idempotency_keys WHERE account_id = " + fx.accountId());
        long revisionBefore = get(fx, r.id()).ledgerRevision();
        MovementSpec spec = collection("100.00", "0.00", day("2025-02-01"), DatePrecision.EXACT);
        String k = key();
        auditPort.fail.set(true);
        currentUser.set(fx.partA());
        assertThatThrownBy(() -> movements.register(new RegisterMovement(fx.accountId(), r.id(), k, spec, null))).isInstanceOf(IllegalStateException.class);
        auditPort.fail.set(false);
        assertThat(count("receivable_movements WHERE receivable_id = " + r.id())).isEqualTo(movementsBefore);
        assertThat(count("receivable_idempotency_keys WHERE account_id = " + fx.accountId())).isEqualTo(keysBefore);
        assertThat(get(fx, r.id()).ledgerRevision()).isEqualTo(revisionBefore);
        assertInvariants(r.id());
        // the same key can be used again and now succeeds as a creation, not a replay
        var retry = movements.register(new RegisterMovement(fx.accountId(), r.id(), k, spec, null));
        assertThat(retry.replayed()).isFalse();
        // business errors also release the key
        String badKey = key();
        assertCode(() -> movements.register(new RegisterMovement(fx.accountId(), r.id(), badKey, collection("99999999.00", "0.00", null, DatePrecision.UNKNOWN), null)), "COLLECTION_EXCEEDS_OUTSTANDING");
        assertThat(count("receivable_idempotency_keys WHERE idempotency_key = '" + badKey + "'")).isZero();
    }

    @Test
    void everyWriteLeavesExactlyOneAuditEvent() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Auditoría");
        var r = createReceivable(fx, cp, "Aud", opening("100.00"), terms(TermsScope.ORIGINAL, InterestPolicy.UNKNOWN, null, DatePrecision.UNKNOWN, null));
        assertThat(auditCount(fx.accountId(), "COUNTERPARTY_CREATED")).isEqualTo(1);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_CREATED")).isEqualTo(1);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_MOVEMENT_REGISTERED")).isEqualTo(1);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_TERMS_REGISTERED")).isEqualTo(1);
        register(fx, r.id(), collection("10.00", "0.00", null, DatePrecision.UNKNOWN));
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_MOVEMENT_REGISTERED")).isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------ PATCH semantics

    @Test
    void patchWithoutEffectiveChangeWritesAndAuditsNothing() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        currentUser.set(fx.partA());
        var before = jdbc.queryForMap("SELECT updated_at, ledger_revision FROM receivables WHERE id = ?", r.id());
        receivables.update(new UpdateReceivable(fx.accountId(), r.id(), "R", null, null, null, false, null));          // same name, rest untouched
        receivables.update(new UpdateReceivable(fx.accountId(), r.id(), null, null, null, null, false, null));
        assertThat(jdbc.queryForMap("SELECT updated_at, ledger_revision FROM receivables WHERE id = ?", r.id())).isEqualTo(before);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_UPDATED")).isZero();
        var changed = receivables.update(new UpdateReceivable(fx.accountId(), r.id(), "Renombrada", "nota", null, null, false, null));
        assertThat(changed.name()).isEqualTo("Renombrada");
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_UPDATED")).isEqualTo(1);
        // the ledger is never touched by metadata
        assertThat(jdbc.queryForObject("SELECT ledger_revision FROM receivables WHERE id = ?", Long.class, r.id())).isEqualTo(before.get("ledger_revision"));
        assertCode(() -> receivables.update(new UpdateReceivable(fx.accountId(), r.id(), null, null, null, null, false, PriorRecoveryEvidence.INFERRED)),
                "PRIOR_RECOVERY_EVIDENCE_REQUIRES_REPORTED_ORIGINAL");
        var withReported = receivables.update(new UpdateReceivable(fx.accountId(), r.id(), null, null, null, d("1500000.00"), false, PriorRecoveryEvidence.INFERRED));
        assertThat(withReported.amounts().priorRecoveryInferred().amount()).isEqualByComparingTo("500000");
        assertThat(withReported.amounts().priorRecoveryInferred().informational()).isTrue();
        assertThat(withReported.amounts().outstandingPrincipal()).isEqualByComparingTo("1000000");       // informational only: balance untouched
    }

    @Test
    void counterpartyPatchNoopAndNameRules() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Carlos");
        currentUser.set(fx.partA());
        counterparties.update(new UpdateCounterparty(fx.accountId(), cp, "Carlos", null, null));
        counterparties.update(new UpdateCounterparty(fx.accountId(), cp, "  Carlos  ", null, null));
        assertThat(auditCount(fx.accountId(), "COUNTERPARTY_UPDATED")).isZero();
        assertCode(() -> counterparties.create(new CreateCounterparty(fx.accountId(), key(), "  CARLOS ", null, null)), "COUNTERPARTY_NAME_EXISTS");
        long other = counterparty(fx, "Diana");
        assertCode(() -> counterparties.update(new UpdateCounterparty(fx.accountId(), other, "carlos", null, null)), "COUNTERPARTY_NAME_EXISTS");
        counterparties.update(new UpdateCounterparty(fx.accountId(), other, "Diana M.", CounterpartyRelationship.FRIEND, null));
        assertThat(auditCount(fx.accountId(), "COUNTERPARTY_UPDATED")).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ counterparties lifecycle + idempotency

    @Test
    void deactivateReactivateWithIdempotencyAndRollbackOfKey() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Elena");
        var r = createReceivable(fx, cp, "Con deuda", opening("100.00"));
        currentUser.set(fx.partA());
        String k = key();
        assertCode(() -> counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, k)), "COUNTERPARTY_HAS_ACTIVE_RECEIVABLES");
        assertThat(count("receivable_idempotency_keys WHERE idempotency_key = '" + k + "'")).isZero();          // failed attempt released the key
        register(fx, r.id(), collection("100.00", "0.00", null, DatePrecision.UNKNOWN));                         // PAID is not active debt... still counts as ACTIVE? see below
        var res = counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, k));
        assertThat(res.counterparty().status()).isEqualTo(CounterpartyStatus.INACTIVE);
        var replay = counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, k));
        assertThat(replay.replayed()).isTrue();
        assertThat(auditCount(fx.accountId(), "COUNTERPARTY_DEACTIVATED")).isEqualTo(1);
        assertCode(() -> counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, key())), "COUNTERPARTY_ALREADY_INACTIVE");
        assertCode(() -> createReceivable(fx, cp, "Nueva", opening("5.00")), "COUNTERPARTY_INACTIVE");
        String rk = key();
        assertThat(counterparties.reactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, rk)).counterparty().status()).isEqualTo(CounterpartyStatus.ACTIVE);
        assertThat(counterparties.reactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, rk)).replayed()).isTrue();
        // the same key for a different counterparty is a different request
        long other = counterparty(fx, "Fabio");
        assertCode(() -> counterparties.reactivate(new ChangeCounterpartyStatus(fx.accountId(), other, rk)), "IDEMPOTENCY_KEY_CONFLICT");
    }

    @Test
    void reactivationFailsWhenTheNameWasTakenMeanwhile() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Gloria");
        currentUser.set(fx.partA());
        counterparties.deactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, key()));
        counterparty(fx, "gloria");
        assertCode(() -> counterparties.reactivate(new ChangeCounterpartyStatus(fx.accountId(), cp, key())), "COUNTERPARTY_NAME_EXISTS");
    }

    @Test
    void createReceivableIdempotencyPayloadAndAuthorizationOnReplay() {
        Fx fx = fixture();
        Fx stranger = fixture();
        long cp = counterparty(fx, "Héctor");
        currentUser.set(fx.partA());
        String k = key();
        CreateReceivable cmd = new CreateReceivable(fx.accountId(), k, cp, fx.partA(), "Préstamo", null, null, null, PriorRecoveryEvidence.NONE, null, DatePrecision.UNKNOWN,
                opening("250.00"), null);
        var first = receivables.create(cmd);
        var replay = receivables.create(cmd);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.receivable().id()).isEqualTo(first.receivable().id());
        assertThat(count("receivables WHERE account_id = " + fx.accountId())).isEqualTo(1);
        CreateReceivable changed = new CreateReceivable(fx.accountId(), k, cp, fx.partA(), "Préstamo", null, null, null, PriorRecoveryEvidence.NONE, null, DatePrecision.UNKNOWN,
                opening("251.00"), null);
        assertCode(() -> receivables.create(changed), "IDEMPOTENCY_KEY_CONFLICT");
        // authorization is evaluated before the key on replay too
        currentUser.set(stranger.partA());
        assertThatThrownBy(() -> receivables.create(cmd)).isInstanceOf(DomainException.class);
        assertCode(() -> { currentUser.set(fx.partA()); receivables.create(new CreateReceivable(fx.accountId(), "short", cp, fx.partA(), "P", null, null, null, null, null, DatePrecision.UNKNOWN, opening("1"), null)); },
                "IDEMPOTENCY_KEY_REQUIRED");
    }

    // ------------------------------------------------------------------------------------------ isolation

    @Test
    void accountsAreIsolated() {
        Fx a = fixture();
        Fx b = fixture();
        long cpA = counterparty(a, "Aislada");
        var recA = createReceivable(a, cpA, "A", opening("100.00"));
        currentUser.set(b.partA());
        assertThatThrownBy(() -> receivables.get(a.accountId(), recA.id())).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> receivables.list(a.accountId(), null, null, null, false, 0, 10)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> summaries.summary(a.accountId(), null, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> counterparties.list(a.accountId(), null)).isInstanceOf(DomainException.class);
        // own account but another account's ids -> not found
        assertCode(() -> receivables.get(b.accountId(), recA.id()), "RECEIVABLE_NOT_FOUND");
        assertCode(() -> counterparties.get(b.accountId(), cpA), "COUNTERPARTY_NOT_FOUND");
        assertCode(() -> receivables.create(new CreateReceivable(b.accountId(), key(), cpA, b.partA(), "X", null, null, null, null, null, DatePrecision.UNKNOWN, opening("1"), null)), "COUNTERPARTY_NOT_FOUND");
        assertCode(() -> movements.register(new RegisterMovement(b.accountId(), recA.id(), key(), collection("1", "0", null, DatePrecision.UNKNOWN), null)), "RECEIVABLE_NOT_FOUND");
        // unauthenticated
        currentUser.clear();
        assertThatThrownBy(() -> receivables.get(a.accountId(), recA.id())).isInstanceOf(DomainException.class);
        assertThat(receivables.getClass()).isNotNull();
    }

    // ------------------------------------------------------------------------------------------ terms

    @Test
    void termsVersioningCorrectionsAndCurrentValidity() {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Términos"), "T", opening("100.00"), terms(TermsScope.ORIGINAL, InterestPolicy.UNKNOWN, null, DatePrecision.UNKNOWN, null));
        assertThat(r.originalTerms().versionNumber()).isEqualTo(1);
        assertThat(r.currentTerms().id()).isEqualTo(r.originalTerms().id());
        assertCode(() -> registerTerms(fx, r.id(), terms(TermsScope.ORIGINAL, InterestPolicy.NONE, null, DatePrecision.UNKNOWN, null)), "TERMS_ORIGINAL_ALREADY_EXISTS");

        var amend = registerTerms(fx, r.id(), terms(TermsScope.AMENDMENT, InterestPolicy.FORGIVEN_FUTURE, day("2025-06-01"), DatePrecision.EXACT, null)).terms();
        assertThat(amend.logicalPosition()).isEqualTo(1);
        assertThat(amend.versionNumber()).isEqualTo(2);
        assertThat(get(fx, r.id()).currentTerms().id()).isEqualTo(amend.id());
        // provably earlier than the current one: must be a correction, not a new amendment
        assertCode(() -> registerTerms(fx, r.id(), terms(TermsScope.AMENDMENT, InterestPolicy.NONE, day("2025-01-01"), DatePrecision.EXACT, null)), "TERMS_EFFECTIVE_BEFORE_CURRENT");
        // correcting the ORIGINAL (registered first, corrected last) must not become the current terms
        var corrected = registerTerms(fx, r.id(), terms(TermsScope.ORIGINAL, InterestPolicy.NONE, null, DatePrecision.UNKNOWN, r.originalTerms().id()));
        assertThat(corrected.terms().versionNumber()).isEqualTo(3);
        assertThat(corrected.terms().logicalPosition()).isZero();
        assertThat(corrected.voided().status()).isEqualTo(TermsStatus.VOIDED);
        var view = get(fx, r.id());
        assertThat(view.originalTerms().id()).isEqualTo(corrected.terms().id());
        assertThat(view.currentTerms().id()).isEqualTo(amend.id());
        // a correction cannot change the scope
        assertCode(() -> registerTerms(fx, r.id(), terms(TermsScope.ORIGINAL, InterestPolicy.NONE, null, DatePrecision.UNKNOWN, amend.id())), "TERMS_INVALID");
    }

    @Test
    void termsVoidIsTerminalAndAuditedAndHistoryIsListed() {
        Fx fx = fixture();
        var r = createReceivable(fx, counterparty(fx, "Void"), "V", opening("100.00"), terms(TermsScope.ORIGINAL, InterestPolicy.UNKNOWN, null, DatePrecision.UNKNOWN, null));
        var amend = registerTerms(fx, r.id(), terms(TermsScope.AMENDMENT, InterestPolicy.NONE, day("2025-06-01"), DatePrecision.EXACT, null)).terms();
        currentUser.set(fx.partA());
        String k = key();
        var voided = terms.voidVersion(new VoidTerms(fx.accountId(), r.id(), amend.id(), k, "Registrada por error"));
        assertThat(voided.voided().status()).isEqualTo(TermsStatus.VOIDED);
        assertThat(terms.voidVersion(new VoidTerms(fx.accountId(), r.id(), amend.id(), k, "Registrada por error")).replayed()).isTrue();
        assertCode(() -> terms.voidVersion(new VoidTerms(fx.accountId(), r.id(), amend.id(), key(), "Registrada por error")), "TERMS_ALREADY_VOIDED");
        assertThat(get(fx, r.id()).currentTerms().id()).isEqualTo(r.originalTerms().id());
        assertThat(terms.list(fx.accountId(), r.id())).hasSize(2);
        assertThat(auditCount(fx.accountId(), "RECEIVABLE_TERMS_VOIDED")).isEqualTo(1);
        assertCode(() -> terms.voidVersion(new VoidTerms(fx.accountId(), r.id(), 999_999_999L, key(), "No existe esta")), "RECEIVABLE_TERMS_NOT_FOUND");
    }

    @Test
    void termsValidation() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        assertCode(() -> registerTerms(fx, r.id(), terms(TermsScope.AMENDMENT, InterestPolicy.NONE, TODAY.plusDays(2), DatePrecision.EXACT, null)), "TERMS_EFFECTIVE_DATE_FUTURE");
        assertCode(() -> registerTerms(fx, r.id(), terms(TermsScope.AMENDMENT, InterestPolicy.NONE, LocalDate.of(TODAY.getYear() + 1, 1, 1), DatePrecision.YEAR, null)), "TERMS_EFFECTIVE_DATE_FUTURE");
        assertCode(() -> registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.FIXED_INSTALLMENTS, 12, d("100.00"), null, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "Motivo ok", null, null)),
                "TERMS_PERIODICITY_REQUIRED");
        assertCode(() -> registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.FIXED_INSTALLMENTS, null, d("100.00"), Periodicity.MONTHLY, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "Motivo ok", null, null)),
                "TERMS_INVALID");
        assertCode(() -> registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.STATED_RATE, null, null, DatePrecision.UNKNOWN, "Motivo ok", null, null)),
                "TERMS_INVALID");
        assertCode(() -> registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.NONE, d("0.02"), null, DatePrecision.UNKNOWN, "Motivo ok", null, null)),
                "TERMS_INVALID");
        assertCode(() -> registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.UNSPECIFIED, null, null, null, InterestPolicy.NONE, null, null, DatePrecision.UNKNOWN, "abc", null, null)), "REASON_REQUIRED");
        // valid: unknown periodicity, stated rate, no derived schedule anywhere
        var ok = registerTerms(fx, r.id(), new TermsSpec(TermsScope.AMENDMENT, ScheduleKind.FIXED_INSTALLMENTS, 12, d("100.00"), Periodicity.UNKNOWN, InterestPolicy.STATED_RATE, d("0.02"),
                day("2025-01-01"), DatePrecision.EXACT, "Acordado", null, null)).terms();
        assertThat(ok.periodicity()).isEqualTo(Periodicity.UNKNOWN);
        assertThat(ok.statedPeriodicRate()).isEqualByComparingTo("0.02");
        assertThat(get(fx, r.id()).amounts().outstandingPrincipal()).isEqualByComparingTo("1000000");     // terms never touch the balance
        // idempotent replay
        currentUser.set(fx.partA());
        String k = key();
        TermsSpec spec = terms(TermsScope.AMENDMENT, InterestPolicy.NONE, day("2025-09-01"), DatePrecision.EXACT, null);
        var first = terms.register(new RegisterTerms(fx.accountId(), r.id(), k, spec));
        assertThat(terms.register(new RegisterTerms(fx.accountId(), r.id(), k, spec)).replayed()).isTrue();
        assertThat(terms.register(new RegisterTerms(fx.accountId(), r.id(), k, spec)).terms().id()).isEqualTo(first.terms().id());
    }

    // ------------------------------------------------------------------------------------------ summary

    @Test
    void summaryHandlesExactMonthYearPartialAndUnknownDates() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Resumen");
        var r = createReceivable(fx, cp, "S", opening("10000000.00"));
        register(fx, r.id(), collection("100.00", "10.00", day("2025-04-01"), DatePrecision.EXACT));
        register(fx, r.id(), collection("50.00", "0.00", day("2025-02-01"), DatePrecision.EXACT));
        register(fx, r.id(), collection("200.00", "0.00", day("2025-05-01"), DatePrecision.MONTH));
        register(fx, r.id(), collection("300.00", "0.00", day("2025-03-01"), DatePrecision.MONTH));
        register(fx, r.id(), collection("400.00", "0.00", day("2025-01-01"), DatePrecision.YEAR));
        register(fx, r.id(), collection("500.00", "0.00", null, DatePrecision.UNKNOWN));
        register(fx, r.id(), collection("600.00", "0.00", day("2026-01-01"), DatePrecision.YEAR));
        var cancelledOne = createReceivable(fx, cp, "Cancelada", opening("999.00"));
        currentUser.set(fx.partA());
        receivables.cancel(new CancelReceivable(fx.accountId(), cancelledOne.id(), key(), "Ya no aplica"));

        var s1 = summaries.summary(fx.accountId(), day("2025-03-10"), day("2025-08-20"));
        assertThat(s1.current().notLiquidity()).isTrue();
        assertThat(s1.current().totals().receivablesCount().cancelled()).isEqualTo(1);
        assertThat(s1.current().totals().receivablesCount().active()).isEqualTo(1);
        assertThat(s1.current().totals().outstandingPrincipal()).isEqualByComparingTo("9997850");           // cancelled excluded from balances
        assertThat(s1.current().totals().openingPrincipal()).isEqualByComparingTo("10000000");
        assertThat(s1.periodMovements().includedInGeneralCashflow()).isFalse();
        assertThat(s1.periodMovements().confirmedTotals().principalRecoveredRegistered()).isEqualByComparingTo("300");   // 100 exact (Apr) + 200 MONTH May
        assertThat(s1.periodMovements().confirmedTotals().interestCollectedRegistered()).isEqualByComparingTo("10");
        assertThat(s1.periodMovements().months()).extracting(PeriodRow::period).containsExactly("2025-04", "2025-05");
        assertThat(s1.periodMovements().months().get(1).approximate()).isTrue();
        assertThat(s1.periodMovements().months().get(0).approximate()).isFalse();
        assertThat(s1.periodMovements().partialOverlapWithRange().movementsCount()).isEqualTo(2);                         // MONTH Mar (crosses from) + YEAR 2025
        assertThat(s1.periodMovements().partialOverlapWithRange().amounts().principalRecoveredRegistered()).isEqualByComparingTo("700");
        assertThat(s1.periodMovements().yearOnlyWithinRange().movementsCount()).isZero();
        assertThat(s1.periodMovements().undated().amounts().principalRecoveredRegistered()).isEqualByComparingTo("500");
        assertThat(s1.periodMovements().months().get(0).byCashEffect()).extracting(CashEffectAmounts::cashEffect).containsExactly(CashEffect.NONE);

        var s2 = summaries.summary(fx.accountId(), day("2024-01-01"), day("2025-12-31"));
        assertThat(s2.periodMovements().yearOnlyWithinRange().movementsCount()).isEqualTo(1);
        assertThat(s2.periodMovements().yearOnlyWithinRange().amounts().principalRecoveredRegistered()).isEqualByComparingTo("400");
        assertThat(s2.periodMovements().partialOverlapWithRange().movementsCount()).isZero();
        assertThat(s2.periodMovements().months()).extracting(PeriodRow::period).containsExactly("2025-02", "2025-03", "2025-04", "2025-05");
        // the opening balance is neither a disbursement nor a cash movement
        assertThat(s2.periodMovements().confirmedTotals().disbursementsRegistered()).isEqualByComparingTo("0");
        // determinism
        assertThat(summaries.summary(fx.accountId(), day("2024-01-01"), day("2025-12-31")).periodMovements().months()).isEqualTo(s2.periodMovements().months());
        assertCode(() -> summaries.summary(fx.accountId(), day("2023-01-01"), day("2025-12-31")), "SUMMARY_RANGE_TOO_LARGE");
        assertCode(() -> summaries.summary(fx.accountId(), day("2025-12-31"), day("2025-01-01")), "SUMMARY_RANGE_INVALID");
        assertThat(summaries.summary(fx.accountId(), null, null).periodMovements().to()).isEqualTo(TODAY);
    }

    @Test
    void summaryByCashEffectKeepsRealCashApart() {
        Fx fx = fixture();
        var r = newReceivable(fx);
        register(fx, r.id(), cashCollection(fx, "100.00", "5.00", day("2025-05-05")));
        register(fx, r.id(), collection("10.00", "0.00", day("2025-05-06"), DatePrecision.EXACT));
        var row = summaries.summary(fx.accountId(), day("2025-01-01"), day("2025-12-31")).periodMovements().months().get(0);
        assertThat(row.byCashEffect()).extracting(CashEffectAmounts::cashEffect).containsExactly(CashEffect.NONE, CashEffect.CASH_INFLOW);
        assertThat(row.byCashEffect().get(1).principalRecoveredRegistered()).isEqualByComparingTo("100");
        assertThat(row.byCashEffect().get(0).principalRecoveredRegistered()).isEqualByComparingTo("10");
    }

    // ------------------------------------------------------------------------------------------ listing, N+1, analytics

    @Test
    void listingIsPagedSortedAndDeterministic() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Lista");
        for (int i = 0; i < 5; i++) {
            createReceivable(fx, cp, "Cuenta " + i, opening((i + 1) + "00.00"));
        }
        currentUser.set(fx.partA());
        var page1 = receivables.list(fx.accountId(), null, null, "outstanding", true, 0, 2);
        var page2 = receivables.list(fx.accountId(), null, null, "outstanding", true, 1, 2);
        assertThat(page1.totalElements()).isEqualTo(5);
        assertThat(page1.totalPages()).isEqualTo(3);
        assertThat(page1.items()).extracting(v -> v.amounts().outstandingPrincipal().intValue()).containsExactly(500, 400);
        assertThat(page2.items()).extracting(v -> v.amounts().outstandingPrincipal().intValue()).containsExactly(300, 200);
        assertThat(receivables.list(fx.accountId(), ReceivableState.PAID, null, null, false, 0, 10).items()).isEmpty();
        assertThat(receivables.list(fx.accountId(), null, null, "injection; DROP TABLE x", false, 0, 10).items()).hasSize(5);
    }

    @Test
    void sqlStatementCountDoesNotGrowWithTheNumberOfRecords() {
        Fx fx = fixture();
        long cp = counterparty(fx, "N+1");
        long[] statements = new long[3];
        int[] sizes = {2, 10, 30};
        int created = 0;
        for (int s = 0; s < sizes.length; s++) {
            while (created < sizes[s]) {
                var r = createReceivable(fx, cp, "N" + created, opening("1000.00"));
                register(fx, r.id(), collection("1.00", "0.00", null, DatePrecision.UNKNOWN));
                created++;
            }
            currentUser.set(fx.partA());
            SqlStatementRecorder.start();
            var page = receivables.list(fx.accountId(), null, null, null, false, 0, 100);
            summaries.summary(fx.accountId(), null, null);
            statements[s] = SqlStatementRecorder.stop().size();
            assertThat(page.items()).hasSize(sizes[s]);
        }
        assertThat(statements[1]).isEqualTo(statements[0]);
        assertThat(statements[2]).isEqualTo(statements[0]);
        // movements of one receivable: constant too
        var first = receivables.list(fx.accountId(), null, null, null, false, 0, 1).items().get(0);
        for (int i = 0; i < 25; i++) {
            register(fx, first.id(), collection("0.01", "0.00", null, DatePrecision.UNKNOWN));
        }
        SqlStatementRecorder.start();
        assertThat(movements.list(fx.accountId(), first.id())).hasSize(27);
        long listMovements = SqlStatementRecorder.stop().size();
        SqlStatementRecorder.start();
        terms.list(fx.accountId(), first.id());
        long listTerms = SqlStatementRecorder.stop().size();
        assertThat(listMovements).isLessThanOrEqualTo(5);
        assertThat(listTerms).isLessThanOrEqualTo(5);
    }

    @Test
    void existingAnalyticsAreIdenticalWithAndWithoutReceivables() {
        Fx fx = fixture();
        long cat = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Casa", "casa", "EXPENSE", "ACTIVE");
        long inc = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, fx.accountId(), "Nomina", "nomina", "INCOME", "ACTIVE");
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                fx.accountId(), inc, fx.partA(), "Nómina", 10_000_000, "COP", LocalDate.of(2026, 5, 2), "ACTIVE");
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), cat, fx.pmDebit(), fx.partA(), "Mercado", 500_000, "COP", LocalDate.of(2026, 5, 11), "PAID", "ACTIVE", "SIMPLE", "MANUAL");
        String before = analyticsSignature(fx.accountId());
        long expensesBefore = count("expenses WHERE account_id = " + fx.accountId());
        long incomesBefore = count("incomes WHERE account_id = " + fx.accountId());
        long impactsBefore = count("budget_impacts WHERE account_id = " + fx.accountId());

        long cp = counterparty(fx, "Analítica");
        var r = createReceivable(fx, cp, "Sintética", disbursement("2000000.00", day("2026-05-05"), DatePrecision.EXACT));
        register(fx, r.id(), cashCollection(fx, "500000.00", "20000.00", day("2026-05-20")));
        register(fx, r.id(), new MovementSpec(MovementType.DISBURSEMENT, d("100000.00"), null, day("2026-05-21"), DatePrecision.EXACT, CashEffect.CASH_OUTFLOW, null, fx.pmDebit(), fx.partA(), null));
        currentUser.set(fx.partA());
        var movement = movements.list(fx.accountId(), r.id()).get(1);
        movements.cancel(new CancelMovement(fx.accountId(), r.id(), movement.id(), key(), "Registrado por error"));

        String after = analyticsSignature(fx.accountId());
        assertThat(after.length()).isGreaterThan(20);
        assertThat(after).isEqualTo(before);
        assertThat(count("expenses WHERE account_id = " + fx.accountId())).isEqualTo(expensesBefore);
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(incomesBefore);
        assertThat(count("budget_impacts WHERE account_id = " + fx.accountId())).isEqualTo(impactsBefore);
    }

    private String analyticsSignature(long accountId) {
        StringBuilder sb = new StringBuilder();
        for (int year = 2025; year <= 2026; year++) {
            LocalDate from = LocalDate.of(year, 1, 1), to = LocalDate.of(year, 12, 31);
            sb.append(analytics.getCashflowSummary(new CashflowSummaryQuery(accountId, from, to, null, null, null))).append('|')
                    .append(analytics.getCashflow(accountId, from, to, CashflowGroupBy.MONTH, null)).append('\n');
        }
        return sb.toString().replaceAll("generatedAt=[^\\],]*", "generatedAt=*");
    }

    @SuppressWarnings("unused")
    private static List<String> unused() {
        return List.of();
    }
}
