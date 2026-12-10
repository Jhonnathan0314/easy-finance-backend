package com.easyfinance.receivables;

import com.easyfinance.receivables.domain.DatePrecision;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Direct SQL: every CHECK, FK, partial index and trigger of V30..V32, including NULL operands (the database is the last line of defence). */
class ReceivablesSqlConstraintsIT extends ReceivablesITSupport {

    @Autowired PlatformTransactionManager txManager;

    private static final String MOV = "INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, movement_date, date_precision, "
            + "cash_effect, cash_none_reason, payment_method_id, participant_id, notes, replaces_movement_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";

    record Base(Fx fx, long counterpartyId, long receivableId, long openingId) {
    }

    private Base base() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Tercero " + System.nanoTime());
        var r = createReceivable(fx, cp, "Base", opening("1000.00"));
        long openingId = jdbc.queryForObject("SELECT id FROM receivable_movements WHERE receivable_id = ?", Long.class, r.id());
        return new Base(fx, cp, r.id(), openingId);
    }

    private static final java.util.Set<String> HELPERS = java.util.Set.of("rejectsC", "failsC", "rejectsMovement", "rejectsTerms", "insertMovement", "termsRow", "cancelAs", "check");
    private static final String DUMP = System.getProperty("ef06.dump");

    /** The violated rule: constraint name (CHECK/FK/UNIQUE), NOT NULL column or the message raised by a trigger. */
    private static String violated(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        String message = String.valueOf(root.getMessage());
        var constraint = java.util.regex.Pattern.compile("constraint \"([^\"]+)\"").matcher(message);
        if (constraint.find()) {
            return constraint.group(1);
        }
        var column = java.util.regex.Pattern.compile("null value in column \"([^\"]+)\"").matcher(message);
        if (column.find()) {
            return "not-null:" + column.group(1);
        }
        return message.lines().findFirst().orElse(message).replaceFirst("^ERROR: ", "");
    }

    private void check(String expected, Throwable ex) {
        String actual = violated(ex);
        if (DUMP != null) {
            int line = StackWalker.getInstance().walk(frames -> frames
                    .filter(f -> f.getClassName().equals(getClass().getName()) && !f.getMethodName().startsWith("lambda$") && !HELPERS.contains(f.getMethodName()))
                    .findFirst().map(StackWalker.StackFrame::getLineNumber).orElse(-1));
            try {
                java.nio.file.Files.writeString(java.nio.file.Path.of(DUMP), line + "|" + actual + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException io) {
                throw new IllegalStateException(io);
            }
            return;
        }
        assertThat(actual).as("rule violated (expected to contain '%s')", expected).contains(expected);
    }

    /** Fails with a data-access error caused by the expected rule (constraint name, NOT NULL column or trigger message). */
    private void failsC(String expected, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(action);
        assertThat(thrown).as("statement should have been rejected");
        check(expected, thrown);
    }

    private void rejectsC(String expected, String sql, Object... args) {
        failsC(expected, () -> jdbc.update(sql, args));
    }

    private void insertMovement(Base b, String type, String capital, String interest, Object date, String precision, String effect, String reason,
                                Object pm, Object participant, String notes, Object replaces) {
        jdbc.update(MOV, b.fx().accountId(), b.receivableId(), type, d(capital), d(interest), date == null ? null : java.sql.Date.valueOf((java.time.LocalDate) date),
                precision, effect, reason, pm, participant, notes, replaces);
    }

    private void rejectsMovement(String expected, Base b, String type, String capital, String interest, Object date, String precision, String effect, String reason,
                                 Object pm, Object participant, String notes) {
        failsC(expected, () -> insertMovement(b, type, capital, interest, date, precision, effect, reason, pm, participant, notes, null));
    }

    // ------------------------------------------------------------------------------------------ movements: CHECKs (NULL-safe)

    @Test
    void baselineMovementIsAccepted() {
        Base b = base();
        insertMovement(b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null, null);
    }

    @Test
    void noneRequiresReasonAndNotesWhereNeeded() {
        Base b = base();
        rejectsMovement("chk_receivable_movements_none_reason", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null);                       // NULL reason
        rejectsMovement("chk_receivable_movements_none_notes", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, null);                 // NULL notes
        rejectsMovement("chk_receivable_movements_none_notes", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "    ");
        rejectsMovement("chk_receivable_movements_none_notes", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "abc");                // short notes
        rejectsMovement("chk_receivable_movements_none_reason", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "WHATEVER", null, null, "reference 12");
        insertMovement(b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "compensated in kind", null);
    }

    private void insertWithReference(Base b, String reason, String kind, Long id, String text) {
        jdbc.update("INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, cash_effect, cash_none_reason, "
                + "cash_reference_kind, cash_reference_id, cash_reference_text, notes) VALUES (?,?,'COLLECTION',10,0,'NONE',?,?,?,?,'compensado')",
                b.fx().accountId(), b.receivableId(), reason, kind, id, text);
    }

    @Test
    void alreadyRecordedElsewhereNeedsAnExplicitReferenceOfTheRightShape() {
        Base b = base();
        String are = "ALREADY_RECORDED_ELSEWHERE";
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, null, null, null));                                   // no reference at all
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EF_EXPENSE", null, null));                           // EF without id
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EF_EXPENSE", 0L, null));
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EF_INCOME", 5L, "texto libre"));                     // EF with free text
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EXTERNAL_DOCUMENT", null, null));                    // external without text
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EXTERNAL_DOCUMENT", null, "abc"));                   // too short
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EXTERNAL_DOCUMENT", null, "     "));
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "EXTERNAL_DOCUMENT", 5L, "Transferencia abril"));     // external with id
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, are, "BANK", null, "Transferencia abril"));                // unknown kind
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, "NON_CASH", "EXTERNAL_DOCUMENT", null, "Transferencia abril")); // reference on another reason
        failsC("chk_receivable_movements_reference", () -> insertWithReference(b, "HISTORICAL_PRE_REGISTRATION", "EF_EXPENSE", 5L, null));
        insertWithReference(b, are, "EF_INCOME", 5L, null);
        insertWithReference(b, are, "EXTERNAL_DOCUMENT", null, "Transferencia 8834 abril");
        insertWithReference(b, "HISTORICAL_PRE_REGISTRATION", null, null, null);
        failsC("receivable_movements content, identity and cr", () -> jdbc.update("UPDATE receivable_movements SET cash_reference_text = 'cambiado luego' WHERE receivable_id = ? AND cash_reference_text IS NOT NULL", b.receivableId()));
    }

    @Test
    void cashEffectNeedsExactDateMethodAndParticipant() {
        Base b = base();
        var day = java.time.LocalDate.of(2025, 5, 5);
        long pm = b.fx().pmDebit(), p = b.fx().partA();
        rejectsMovement("chk_receivable_movements_cash_ready", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, null, p, null);        // NULL payment method
        rejectsMovement("chk_receivable_movements_cash_ready", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, pm, null, null);       // NULL participant
        rejectsMovement("chk_receivable_movements_cash_ready", b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "CASH_INFLOW", null, pm, p, null);       // no date
        rejectsMovement("chk_receivable_movements_cash_ready", b, "COLLECTION", "10.00", "0.00", day.withDayOfMonth(1), "MONTH", "CASH_INFLOW", null, pm, p, null);
        rejectsMovement("chk_receivable_movements_none_reason", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", "NON_CASH", pm, p, "note here");   // reason with real cash
        insertMovement(b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, pm, p, null, null);
    }

    @Test
    void cashEffectMustMatchTypeAndOpeningIsNeverCash() {
        Base b = base();
        var day = java.time.LocalDate.of(2025, 5, 5);
        long pm = b.fx().pmDebit(), p = b.fx().partA();
        rejectsMovement("chk_receivable_movements_cash_effect", b, "DISBURSEMENT", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, pm, p, null);
        rejectsMovement("chk_receivable_movements_cash_effect", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_OUTFLOW", null, pm, p, null);
        rejectsMovement("chk_receivable_movements_cash_effect", b, "OPENING_BALANCE", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, pm, p, null);
        rejectsMovement("chk_receivable_movements_none_reason", b, "OPENING_BALANCE", "10.00", "0.00", day, "EXACT", "NONE", "NON_CASH", null, null, "some note");
        rejectsMovement("chk_receivable_movements_cash_effect", b, "NOT_A_TYPE", "10.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note");
    }

    @Test
    void amountsScaleAndRangeAreEnforced() {
        Base b = base();
        rejectsMovement("chk_receivable_movements_type_amounts", b, "DISBURSEMENT", "10.00", "1.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note");   // interest on disbursement
        rejectsMovement("chk_receivable_movements_amounts", b, "COLLECTION", "0.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note");      // zero + zero
        rejectsMovement("chk_receivable_movements_amounts", b, "COLLECTION", "-1.00", "5.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note");
        rejectsMovement("chk_receivable_movements_amounts", b, "COLLECTION", "1000000000000.00", "0.00", null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note"); // above range
        rejectsC("not-null:capital_amount", "INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, cash_effect, cash_none_reason) VALUES (?,?,'COLLECTION',NULL,1,'NONE','NON_CASH')",
                b.fx().accountId(), b.receivableId());                                                                                        // NULL capital
        rejectsC("chk_receivable_movements_currency", "INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, interest_amount, cash_effect, cash_none_reason, currency) VALUES (?,?,'COLLECTION',1,0,'NONE','HISTORICAL_PRE_REGISTRATION','USD')",
                b.fx().accountId(), b.receivableId());
    }

    @Test
    void datePrecisionCoherence() {
        Base b = base();
        var day = java.time.LocalDate.of(2025, 5, 15);
        rejectsMovement("chk_receivable_movements_precision", b, "COLLECTION", "10.00", "0.00", day, "UNKNOWN", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null);
        rejectsMovement("chk_receivable_movements_precision", b, "COLLECTION", "10.00", "0.00", null, "EXACT", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null);
        rejectsMovement("chk_receivable_movements_precision", b, "COLLECTION", "10.00", "0.00", day, "MONTH", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null);   // day <> 1
        rejectsMovement("chk_receivable_movements_precision", b, "COLLECTION", "10.00", "0.00", day.withDayOfMonth(1), "YEAR", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null); // month <> 1
        rejectsMovement("chk_receivable_movements_precision", b, "COLLECTION", "10.00", "0.00", day, "DAILY", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null);
        insertMovement(b, "COLLECTION", "10.00", "0.00", day.withDayOfMonth(1), "MONTH", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null, null);
        insertMovement(b, "COLLECTION", "10.00", "0.00", java.time.LocalDate.of(2025, 1, 1), "YEAR", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null, null);
    }

    @Test
    void cancellationMetadataIsAllOrNothing() {
        Base b = base();
        insertMovement(b, "COLLECTION", "10.00", "0.00", null, "UNKNOWN", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null, null);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM receivable_movements WHERE receivable_id = ?", Long.class, b.receivableId());
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        rejectsC("chk_receivable_movements_cancel", "UPDATE receivable_movements SET status = 'CANCELLED' WHERE id = ?", id);                                                    // nothing else
        rejectsC("chk_receivable_movements_cancel", "UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = 'CANCEL', cancelled_at = NOW(), cancelled_by = ? WHERE id = ?", user, id); // NULL reason
        rejectsC("chk_receivable_movements_cancel", "UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = 'CANCEL', cancelled_at = NOW(), cancelled_by = ?, cancel_reason = 'abc' WHERE id = ?", user, id);
        rejectsC("chk_receivable_movements_cancel", "UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = 'BOGUS', cancelled_at = NOW(), cancelled_by = ?, cancel_reason = 'valid reason' WHERE id = ?", user, id);
        rejectsC("chk_receivable_movements_cancel", "UPDATE receivable_movements SET cancel_reason = 'orphan reason' WHERE id = ?", id);                                           // metadata on ACTIVE
        assertThat(jdbc.update("UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = 'CANCEL', cancelled_at = NOW(), cancelled_by = ?, cancel_reason = 'valid reason' WHERE id = ?", user, id)).isEqualTo(1);
        rejectsC("a CANCELLED movement is terminal", "UPDATE receivable_movements SET status = 'ACTIVE', cancel_kind = NULL, cancelled_at = NULL, cancelled_by = NULL, cancel_reason = NULL WHERE id = ?", id); // terminal
    }

    @Test
    void movementContentIsImmutableAndInsertedActive() {
        Base b = base();
        rejectsC("receivable_movements content, identity and cr", "UPDATE receivable_movements SET capital_amount = 1 WHERE id = ?", b.openingId());
        rejectsC("receivable_movements content, identity and cr", "UPDATE receivable_movements SET movement_date = NULL, date_precision = 'UNKNOWN' , notes = 'x' WHERE id = ?", b.openingId());
        rejectsC("receivable_movements content, identity and cr", "UPDATE receivable_movements SET receivable_id = receivable_id + 1 WHERE id = ?", b.openingId());
        rejectsC("receivable_movements content, identity and cr", "UPDATE receivable_movements SET cash_effect = 'NONE', cash_none_reason = 'NON_CASH', notes = 'abcde' WHERE id = ?", b.openingId());
        rejectsC("movements are inserted ACTIVE", "INSERT INTO receivable_movements (account_id, receivable_id, movement_type, capital_amount, cash_effect, status) VALUES (?,?,'DISBURSEMENT',1,'NONE','CANCELLED')",
                b.fx().accountId(), b.receivableId());
    }

    @Test
    void onlyOneActiveOpeningBalance() {
        Base b = base();
        rejectsMovement("uq_receivable_movements_active_opening", b, "OPENING_BALANCE", "5.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null);
    }

    @Test
    void foreignKeysBlockCrossAccountReferences() {
        Base b = base();
        var day = java.time.LocalDate.of(2025, 5, 5);
        rejectsMovement("fk_receivable_movements_payment_method", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, b.fx().otherPm(), b.fx().partA(), null);       // other account's payment method
        rejectsMovement("fk_receivable_movements_participant", b, "COLLECTION", "10.00", "0.00", day, "EXACT", "CASH_INFLOW", null, b.fx().pmDebit(), b.fx().otherPart(), null);   // other account's participant
        rejectsC("fk_receivable_movements_receivable", MOV, b.fx().otherAccountId(), b.receivableId(), "COLLECTION", d("1"), d("0"), null, "UNKNOWN", "NONE", "NON_CASH", null, null, "some note", null); // receivable of another account
        rejectsC("fk_receivables_counterparty", "INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,?,'ACTIVE',5,5)",
                b.fx().otherAccountId(), b.counterpartyId(), b.fx().otherPart(), "cross");                                                     // counterparty of another account
        rejectsC("fk_receivables_owner", "INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, state, opening_principal, principal_outstanding) VALUES (?,?,?,?,'ACTIVE',5,5)",
                b.fx().accountId(), b.counterpartyId(), b.fx().otherPart(), "cross owner");                                                    // owner of another account
    }

    // ------------------------------------------------------------------------------------------ movements: replacement integrity

    private long lastMovement(Base b) {
        return jdbc.queryForObject("SELECT MAX(id) FROM receivable_movements WHERE receivable_id = ?", Long.class, b.receivableId());
    }

    private void cancelAs(long id, String kind, long user) {
        jdbc.update("UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = ?, cancelled_at = NOW(), cancelled_by = ?, cancel_reason = 'valid reason' WHERE id = ?", kind, user, id);
    }

    @Test
    void replacementMustHappenInTheSameTransactionThatCancelsTheReplaced() {
        Base b = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        // (a) replaced still ACTIVE
        failsC("a replacement can only be registered in the s", () -> insertMovement(b, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId()));
        // (b) replaced cancelled in an EARLIER transaction
        cancelAs(b.openingId(), "REPLACE", user);
        failsC("a replacement can only be registered in the s", () -> insertMovement(b, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId()));
    }

    @Test
    void replacementInSameTransactionWorksAndEnforcesTypeUniquenessAndOrder() {
        Base b = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            cancelAs(b.openingId(), "REPLACE", user);
            insertMovement(b, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId());
        });
        long replacement = lastMovement(b);
        // duplicate replacement of the same movement
        failsC("a replacement can only be registered in the s", () -> new TransactionTemplate(txManager).executeWithoutResult(s ->
                insertMovement(b, "OPENING_BALANCE", "8.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId())));
        // type change
        failsC("a replacement keeps the type of the movement ", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            cancelAs(replacement, "REPLACE", user);
            insertMovement(b, "COLLECTION", "1.00", "0.00", null, "UNKNOWN", "NONE", "HISTORICAL_PRE_REGISTRATION", null, null, null, replacement);
        }));
        assertThat(jdbc.queryForObject("SELECT status FROM receivable_movements WHERE id = ?", String.class, replacement)).isEqualTo("ACTIVE");
    }

    @Test
    void twoReplacementsOfTheSameMovementHitTheUniqueIndexEvenInOneTransaction() {
        Base b = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        failsC("uq_receivable_movements_replaces", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            cancelAs(b.openingId(), "REPLACE", user);
            insertMovement(b, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId());
            jdbc.update("UPDATE receivable_movements SET status = 'CANCELLED', cancel_kind = 'REPLACE', cancelled_at = NOW(), cancelled_by = ?, cancel_reason = 'valid reason' "
                    + "WHERE receivable_id = ? AND status = 'ACTIVE'", user, b.receivableId());
            insertMovement(b, "OPENING_BALANCE", "8.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, b.openingId());
        }));
        assertThat(count("receivable_movements WHERE receivable_id = " + b.receivableId())).isEqualTo(1);   // the whole transaction rolled back
    }

    @Test
    void twoCorrectionsOfTheSameTermsVersionHitTheUniqueIndexEvenInOneTransaction() {
        Base b = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        termsRow(b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "UNKNOWN", null, null, "UNKNOWN", null, "valid reason", null);
        long v1 = jdbc.queryForObject("SELECT id FROM receivable_terms WHERE receivable_id = ?", Long.class, b.receivableId());
        failsC("uq_receivable_terms_replaces", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbc.update("UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'valid reason' WHERE id = ?", user, v1);
            termsRow(b, 2, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v1);
            jdbc.update("UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'valid reason' WHERE receivable_id = ? AND status = 'ACTIVE'", user, b.receivableId());
            termsRow(b, 3, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v1);
        }));
        assertThat(count("receivable_terms WHERE receivable_id = " + b.receivableId())).isEqualTo(1);
    }

    @Test
    void replacementCannotCrossReceivablesAccountsOrReferenceItself() {
        Base a = base();
        Base other = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, a.fx().partA());
        // other receivable of ANOTHER account: composite FK
        failsC("a replacement must replace a movement of the ", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            cancelAs(other.openingId(), "REPLACE", user);
            insertMovement(a, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, other.openingId());
        }));
        // another receivable of the SAME account
        long sibling = createReceivable(a.fx(), a.counterpartyId(), "Sibling", opening("50.00")).id();
        long siblingOpening = jdbc.queryForObject("SELECT id FROM receivable_movements WHERE receivable_id = ?", Long.class, sibling);
        failsC("a replacement must replace a movement of the ", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            cancelAs(siblingOpening, "REPLACE", user);
            insertMovement(a, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, siblingOpening);
        }));
        // self reference
        rejectsC("receivable_movements content, identity and cr", "UPDATE receivable_movements SET replaces_movement_id = id WHERE id = ?", a.openingId());
        // non-existing
        failsC("a replacement must replace a movement of the ", () -> insertMovement(a, "OPENING_BALANCE", "7.00", "0.00", null, "UNKNOWN", "NONE", null, null, null, null, 999_999_999L));
        assertThat(count("receivable_movements WHERE receivable_id = " + a.receivableId())).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ receivables

    @Test
    void receivableChecksAreNullSafe() {
        Base b = base();
        String pre = "INSERT INTO receivables (account_id, counterparty_id, owner_participant_id, name, ";
        long a = b.fx().accountId(), cp = b.counterpartyId(), o = b.fx().partA();
        rejectsC("chk_receivables_prior_recovery", pre + "state, opening_principal, principal_outstanding, prior_recovery_evidence) VALUES (?,?,?,'x','ACTIVE',5,5,'INFERRED')", a, cp, o);     // evidence without reported (NULL)
        rejectsC("chk_receivables_ledger_revision", pre + "state, opening_principal, principal_outstanding, ledger_revision) VALUES (?,?,?,'x','ACTIVE',5,5,-1)", a, cp, o);
        rejectsC("chk_receivables_balance_equation", pre + "state, opening_principal, principal_outstanding) VALUES (?,?,?,'x','PAID',5,0)", a, cp, o);                                          // balance equation
        rejectsC("chk_receivables_state_balance", pre + "state, opening_principal, principal_outstanding) VALUES (?,?,?,'x','PAID',5,5)", a, cp, o);                                          // PAID with balance
        rejectsC("chk_receivables_state_balance", pre + "state, opening_principal, principal_outstanding) VALUES (?,?,?,'x','ACTIVE',0,0)", a, cp, o);                                        // ACTIVE with zero
        rejectsC("chk_receivables_cancel_metadata", pre + "state, principal_outstanding, cancelled_at) VALUES (?,?,?,'x','CANCELLED',0,NOW())", a, cp, o);                                       // cancelled without by/reason
        rejectsC("chk_receivables_cancel_metadata", pre + "state, principal_outstanding, cancelled_at, cancelled_by, cancel_reason) VALUES (?,?,?,'x','CANCELLED',0,NOW(),1,'abc')", a, cp, o);
        rejectsC("chk_receivables_cancel_metadata", pre + "state, opening_principal, principal_outstanding, cancel_reason) VALUES (?,?,?,'x','ACTIVE',5,5,'orphan reason')", a, cp, o);
        rejectsC("chk_receivables_reported_original", pre + "state, opening_principal, principal_outstanding, reported_original_principal) VALUES (?,?,?,'x','ACTIVE',5,5,0)", a, cp, o);
        rejectsC("chk_receivables_originated", pre + "state, opening_principal, principal_outstanding, originated_precision) VALUES (?,?,?,'x','ACTIVE',5,5,'EXACT')", a, cp, o);            // EXACT without date
        rejectsC("chk_receivables_name", pre + "state, opening_principal, principal_outstanding) VALUES (?,?,?,'   ','ACTIVE',5,5)", a, cp, o);
        rejectsC("chk_receivables_amount_range", pre + "state, opening_principal, principal_outstanding) VALUES (?,?,?,'x','ACTIVE',1000000000000,1000000000000)", a, cp, o);
    }

    @Test
    void receivableGuardsIdentityTerminalCancelledAndRevision() {
        Base b = base();
        rejectsC("receivables identity and creation columns are", "UPDATE receivables SET account_id = ? WHERE id = ?", b.fx().otherAccountId(), b.receivableId());
        rejectsC("receivables identity and creation columns are", "UPDATE receivables SET counterparty_id = counterparty_id + 1 WHERE id = ?", b.receivableId());
        jdbc.update("UPDATE receivables SET ledger_revision = 5 WHERE id = ?", b.receivableId());
        rejectsC("ledger_revision can never decrease", "UPDATE receivables SET ledger_revision = 4 WHERE id = ?", b.receivableId());
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        jdbc.update("UPDATE receivables SET state='CANCELLED', opening_principal=0, principal_outstanding=0, cancelled_at=NOW(), cancelled_by=?, cancel_reason='valid reason' WHERE id=?",
                user, b.receivableId());
        rejectsC("a CANCELLED receivable is terminal and cannot", "UPDATE receivables SET name = 'again' WHERE id = ?", b.receivableId());
    }

    @Test
    void counterpartyChecks() {
        Fx fx = fixture();
        rejectsC("chk_counterparties_name", "INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, '  ', 'x')", fx.accountId());
        rejectsC("chk_counterparties_name", "INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, 'x', '')", fx.accountId());
        rejectsC("chk_counterparties_relationship", "INSERT INTO counterparties (account_id, name, normalized_name, relationship) VALUES (?, 'x', 'x', 'BOSS')", fx.accountId());
        rejectsC("chk_counterparties_status", "INSERT INTO counterparties (account_id, name, normalized_name, status) VALUES (?, 'x', 'x', 'GONE')", fx.accountId());
        jdbc.update("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, 'Ana', 'ana')", fx.accountId());
        rejectsC("uq_counterparties_active_name", "INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, 'ANA', 'ana')", fx.accountId());
        jdbc.update("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, 'Ana', 'ana')", fx.otherAccountId());  // another account may reuse it
        jdbc.update("UPDATE counterparties SET status = 'INACTIVE' WHERE account_id = ? AND normalized_name = 'ana'", fx.accountId());
        jdbc.update("INSERT INTO counterparties (account_id, name, normalized_name) VALUES (?, 'Ana', 'ana')", fx.accountId());      // inactive name is free
        rejectsC("counterparties identity and creation columns ", "UPDATE counterparties SET account_id = ? WHERE account_id = ? AND normalized_name = 'ana' AND status = 'ACTIVE'", fx.otherAccountId(), fx.accountId());
    }

    // ------------------------------------------------------------------------------------------ idempotency registry

    @Test
    void idempotencyRegistryChecks() {
        Fx fx = fixture();
        String hash = "a".repeat(64);
        String ins = "INSERT INTO receivable_idempotency_keys (account_id, operation, idempotency_key, request_hash, resource_type, resource_id) VALUES (?,?,?,?,?,?)";
        rejectsC("chk_receivable_idempotency_resource", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123456", hash, "RECEIVABLE", null);       // type without id
        rejectsC("chk_receivable_idempotency_resource", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123457", hash, null, 5L);                 // id without type
        rejectsC("chk_receivable_idempotency_resource", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123458", hash, "RECEIVABLE", 0L);
        rejectsC("chk_receivable_idempotency_resource", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123459", hash, "WHATEVER", 5L);
        rejectsC("chk_receivable_idempotency_key", ins, fx.accountId(), "CREATE_RECEIVABLE", "short", hash, null, null);
        rejectsC("chk_receivable_idempotency_hash", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123460", "A".repeat(64), null, null);    // upper-case hex
        rejectsC("chk_receivable_idempotency_hash", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123461", "abc", null, null);
        rejectsC("chk_receivable_idempotency_operation", ins, fx.accountId(), "DO_SOMETHING", "key-123462", hash, null, null);
        rejectsC("fk_receivable_idempotency_account", ins, 999_999_999L, "CREATE_RECEIVABLE", "key-123463", hash, null, null);                 // unknown account
        jdbc.update(ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123464", hash, null, null);
        rejectsC("uq_receivable_idempotency", ins, fx.accountId(), "CREATE_RECEIVABLE", "key-123464", hash, null, null);               // duplicate
        jdbc.update(ins, fx.accountId(), "CANCEL_RECEIVABLE", "key-123464", hash, null, null);           // same key, other operation
    }

    // ------------------------------------------------------------------------------------------ terms

    private static final String TERMS = "INSERT INTO receivable_terms (account_id, receivable_id, version_number, logical_position, scope, schedule_kind, agreed_installment_count, "
            + "installment_amount, periodicity, interest_policy, stated_periodic_rate, rate_period, effective_on, effective_precision, reason, replaces_version_id) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private void termsRow(Base b, int version, int position, String scope, String schedule, Integer count, Object amount, String periodicity, String policy,
                          Object rate, String ratePeriod, String precision, Object date, String reason, Object replaces) {
        jdbc.update(TERMS, b.fx().accountId(), b.receivableId(), version, position, scope, schedule, count, amount, periodicity, policy, rate, ratePeriod,
                date, precision, reason, replaces);
    }

    private void rejectsTerms(String expected, Base b, int version, int position, String scope, String schedule, Integer count, Object amount, String periodicity, String policy,
                              Object rate, String ratePeriod, String precision, Object date, String reason) {
        failsC(expected, () -> termsRow(b, version, position, scope, schedule, count, amount, periodicity, policy, rate, ratePeriod, precision, date, reason, null));
    }

    @Test
    void termsChecksAreNullSafe() {
        Base b = base();
        var amt = d("100.00");
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "FIXED_INSTALLMENTS", null, amt, "MONTHLY", "NONE", null, null, "UNKNOWN", null, "valid reason");  // NULL count
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "FIXED_INSTALLMENTS", 12, null, "MONTHLY", "NONE", null, null, "UNKNOWN", null, "valid reason");   // NULL amount
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "FIXED_INSTALLMENTS", 12, amt, null, "NONE", null, null, "UNKNOWN", null, "valid reason");         // NULL periodicity
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "FIXED_AMOUNT", null, null, "MONTHLY", "NONE", null, null, "UNKNOWN", null, "valid reason");
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "FIXED_AMOUNT", 3, amt, "MONTHLY", "NONE", null, null, "UNKNOWN", null, "valid reason");           // count in FIXED_AMOUNT
        rejectsTerms("chk_receivable_terms_schedule", b, 1, 0, "ORIGINAL", "UNSPECIFIED", 3, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason");
        rejectsTerms("chk_receivable_terms_interest", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "STATED_RATE", null, null, "UNKNOWN", null, "valid reason");     // STATED_RATE without rate
        rejectsTerms("chk_receivable_terms_interest", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "STATED_RATE", d("0.02"), null, "UNKNOWN", null, "valid reason"); // without rate_period
        rejectsTerms("chk_receivable_terms_interest", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", d("0.02"), "MONTHLY", "UNKNOWN", null, "valid reason");  // rate with NONE
        rejectsTerms("chk_receivable_terms_interest", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "STATED_RATE", d("1.5"), "MONTHLY", "UNKNOWN", null, "valid reason");
        rejectsTerms("chk_receivable_terms_effective", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "EXACT", null, "valid reason");              // EXACT without date
        rejectsTerms("chk_receivable_terms_reason", b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "abc");                       // short reason
        rejectsTerms("chk_receivable_terms_position_scope", b, 1, 1, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason");              // ORIGINAL at position 1
        rejectsTerms("chk_receivable_terms_position_scope", b, 1, 0, "AMENDMENT", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason");             // AMENDMENT at position 0
        rejectsTerms("chk_receivable_terms_version", b, 0, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason");              // version 0
        termsRow(b, 1, 0, "ORIGINAL", "FIXED_INSTALLMENTS", 12, amt, "UNKNOWN", "STATED_RATE", d("0.02"), "MONTHLY", "UNKNOWN", null, "valid reason", null);
    }

    @Test
    void termsUniquenessImmutabilityAndCorrectionIntegrity() {
        Base b = base();
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, b.fx().partA());
        termsRow(b, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "UNKNOWN", null, null, "UNKNOWN", null, "valid reason", null);
        long v1 = jdbc.queryForObject("SELECT id FROM receivable_terms WHERE receivable_id = ?", Long.class, b.receivableId());
        // one ACTIVE version per logical position; version numbers unique
        rejectsTerms("uq_receivable_terms_active_position", b, 2, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "UNKNOWN", null, null, "UNKNOWN", null, "valid reason");
        rejectsTerms("uq_receivable_terms_version", b, 1, 1, "AMENDMENT", "UNSPECIFIED", null, null, null, "UNKNOWN", null, null, "UNKNOWN", null, "valid reason");
        // immutability
        rejectsC("receivable_terms content, identity and creati", "UPDATE receivable_terms SET interest_policy = 'NONE' WHERE id = ?", v1);
        rejectsC("receivable_terms content, identity and creati", "UPDATE receivable_terms SET reason = 'another reason' WHERE id = ?", v1);
        rejectsC("receivable_terms content, identity and creati", "UPDATE receivable_terms SET notes = 'tampered' WHERE id = ?", v1);
        rejectsC("receivable_terms content, identity and creati", "UPDATE receivable_terms SET effective_precision = 'YEAR', effective_on = DATE '2025-01-01' WHERE id = ?", v1);
        rejectsC("receivable_terms content, identity and creati", "UPDATE receivable_terms SET replaces_version_id = id WHERE id = ?", v1);
        // void metadata all-or-nothing, then terminal
        rejectsC("chk_receivable_terms_void", "UPDATE receivable_terms SET status = 'VOIDED' WHERE id = ?", v1);
        rejectsC("chk_receivable_terms_void", "UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'abc' WHERE id = ?", user, v1);
        // correction without voiding in the same transaction
        failsC("a correction can only be registered in the sa", () -> termsRow(b, 2, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v1));
        // correction in the same transaction, inheriting scope and position
        new TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbc.update("UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'valid reason' WHERE id = ?", user, v1);
            termsRow(b, 2, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v1);
        });
        rejectsC("a VOIDED terms version is terminal", "UPDATE receivable_terms SET status = 'ACTIVE', voided_at = NULL, voided_by = NULL, void_reason = NULL WHERE id = ?", v1);      // VOIDED is terminal
        // a correction cannot change position (would become a new amendment) nor be duplicated
        long v2 = jdbc.queryForObject("SELECT id FROM receivable_terms WHERE receivable_id = ? AND version_number = 2", Long.class, b.receivableId());
        failsC("a correction inherits the scope and logical p", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbc.update("UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'valid reason' WHERE id = ?", user, v2);
            termsRow(b, 3, 1, "AMENDMENT", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v2);
        }));
        failsC("a correction can only be registered in the sa", () -> new TransactionTemplate(txManager).executeWithoutResult(s ->
                termsRow(b, 3, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", v1)));
    }

    @Test
    void termsCannotReferenceVersionsOfOtherReceivablesOrAccounts() {
        Base a = base();
        Base other = base();
        termsRow(other, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "UNKNOWN", null, null, "UNKNOWN", null, "valid reason", null);
        long otherTerms = jdbc.queryForObject("SELECT id FROM receivable_terms WHERE receivable_id = ?", Long.class, other.receivableId());
        long user = jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class, other.fx().partA());
        failsC("a correction must replace a version of the sa", () -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbc.update("UPDATE receivable_terms SET status = 'VOIDED', voided_at = NOW(), voided_by = ?, void_reason = 'valid reason' WHERE id = ?", user, otherTerms);
            termsRow(a, 1, 0, "ORIGINAL", "UNSPECIFIED", null, null, null, "NONE", null, null, "UNKNOWN", null, "valid reason", otherTerms);
        }));
        assertThat(count("receivable_terms WHERE receivable_id = " + a.receivableId())).isZero();
        assertThat(DatePrecision.values()).hasSize(4);
    }
}
