package com.easyfinance.cards.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Persistence of the cards module (account-scoped; composite FKs on the schema side). Writers run inside the caller's transaction.
 * Lock order of every writer: account row FOR SHARE -> idempotency key (advisory) -> financial account of the card FOR UPDATE -> statement -> referenced expense FOR UPDATE.
 */
public interface CardRepositoryPort {

    void lockIdempotencyKey(long accountId, String scope, String key);

    /** FOR UPDATE of the financial account row of the card (serialises every writer of that card). */
    void lockCard(long accountId, long financialAccountId);

    // ------------------------------------------------------------------------------------------------ terms
    record TermsRow(long id, long financialAccountId, LocalDate effectiveFrom, LocalDate effectiveTo, BigDecimal creditLimit, String cutRule, Integer cutDay, String dueRule, Integer dueDays, Integer dueDay,
                    BigDecimal eaRate, BigDecimal monthlyRate, BigDecimal defaultRate, String note, String status, Instant createdAt, String requestHash) {
    }

    TermsRow insertTerms(long accountId, long financialAccountId, LocalDate from, BigDecimal creditLimit, String cutRule, Integer cutDay, String dueRule, Integer dueDays, Integer dueDay,
                         BigDecimal eaRate, BigDecimal monthlyRate, BigDecimal defaultRate, String note, String key, String requestHash, Long by);

    Optional<TermsRow> termsByKey(long accountId, String key);

    /** includeCancelled = false: ACTIVE versions only. Ordered by effective_from. */
    List<TermsRow> listTerms(long accountId, long financialAccountId, boolean includeCancelled);

    void closeTerms(long accountId, long termsId, LocalDate effectiveTo, Long by);

    // ------------------------------------------------------------------------------------------------ opening composition
    record CompositionRow(long id, long financialAccountId, LocalDate asOfDate, BigDecimal declaredTotal, BigDecimal installmentCapital, List<Long> installmentDebtIds, String installmentHash,
                          BigDecimal revolvingBalance, String note, String status, Instant createdAt, String requestHash) {
    }

    Optional<CompositionRow> activeComposition(long accountId, long financialAccountId);

    Optional<CompositionRow> compositionByKey(long accountId, String key);

    CompositionRow insertComposition(long accountId, long financialAccountId, LocalDate asOf, BigDecimal declaredTotal, BigDecimal installmentCapital, List<Long> debtIds, String installmentHash,
                                     String note, String key, String requestHash, Long by);

    void cancelComposition(long accountId, long id, Long by);

    // ------------------------------------------------------------------------------------------------ installment debts linked to a card
    record InstallmentDebt(long debtId, String name, BigDecimal principal) {
    }

    /** Remaining principal AT {@code asOf} of the INSTALLMENT_EXPENSE debts whose origin purchase was charged to the card (link in force on the purchase date). Only principal > 0. */
    List<InstallmentDebt> installmentDebtsAt(long accountId, long financialAccountId, LocalDate asOf);

    record InstallmentPayment(long id, long debtId, LocalDate date, BigDecimal amount) {
    }

    /** ACTIVE debt payments (any treatment) of the installment debts linked to the card dated in [from, to]. */
    List<InstallmentPayment> installmentPayments(long accountId, long financialAccountId, LocalDate from, LocalDate to);

    // ------------------------------------------------------------------------------------------------ statements
    record StatementRow(long id, long financialAccountId, LocalDate periodStart, LocalDate cutDate, LocalDate dueDate, BigDecimal previousBalance, BigDecimal purchases, BigDecimal installments,
                        BigDecimal interest, BigDecimal fees, BigDecimal otherCharges, BigDecimal credits, BigDecimal payments, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment,
                        BigDecimal declaredCreditLimit, BigDecimal declaredUsed, BigDecimal declaredAvailable, String sourceRef, String status, Long replacesStatementId, String cancelReason,
                        Instant createdAt, String requestHash) {
    }

    record NewStatement(LocalDate periodStart, LocalDate cutDate, LocalDate dueDate, BigDecimal previousBalance, BigDecimal purchases, BigDecimal installments, BigDecimal interest, BigDecimal fees,
                        BigDecimal otherCharges, BigDecimal credits, BigDecimal payments, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment, BigDecimal declaredCreditLimit,
                        BigDecimal declaredUsed, BigDecimal declaredAvailable, String sourceRef) {
    }

    StatementRow insertStatement(long accountId, long financialAccountId, NewStatement s, Long replacesId, String key, String requestHash, Long by);

    Optional<StatementRow> findStatement(long accountId, long financialAccountId, long id);

    Optional<StatementRow> statementByKey(long accountId, String key);

    /** status null = all. Ordered by cut_date. */
    List<StatementRow> listStatements(long accountId, long financialAccountId, String status);

    void cancelStatement(long accountId, long id, String reason, Long by);

    boolean statementOverlaps(long accountId, long financialAccountId, LocalDate start, LocalDate cut, Long excludeId);

    // ------------------------------------------------------------------------------------------------ movements
    record MovementRow(long id, long financialAccountId, String kind, String direction, String recordingMode, BigDecimal amount, LocalDate date, Long expenseId, String reversedKind, Long statementId,
                       String description, String status, String cancelReason, Instant createdAt, String requestHash) {
    }

    record NewMovement(String kind, String direction, String recordingMode, BigDecimal amount, LocalDate date, Long expenseId, String reversedKind, Long statementId, String description) {
    }

    MovementRow insertMovement(long accountId, long financialAccountId, NewMovement m, String key, String requestHash, Long by);

    Optional<MovementRow> findMovement(long accountId, long financialAccountId, long id);

    Optional<MovementRow> movementByKey(long accountId, String key);

    List<MovementRow> listMovements(long accountId, long financialAccountId, LocalDate from, LocalDate to, String kind, String status, int page, int size);

    long countMovements(long accountId, long financialAccountId, LocalDate from, LocalDate to, String kind, String status);

    void cancelMovement(long accountId, long id, String reason, Long by);

    /** ACTIVE movements dated in [from, to] (all modes). */
    List<MovementRow> activeMovements(long accountId, long financialAccountId, LocalDate from, LocalDate to);

    /** ACTIVE CLASSIFY_EXISTING_EXPENSE amount that references the expense, excluding {@code excludeId}. */
    BigDecimal classifiedFor(long accountId, long expenseId, Long excludeId);

    /** ACTIVE REFUND amount that references the expense, excluding {@code excludeId}. */
    BigDecimal refundedFor(long accountId, long expenseId, Long excludeId);

    // ------------------------------------------------------------------------------------------------ expense of the card
    /** A card charge (ACTIVE simple expense charged to a card by the link in force on its date). resolvedFinancialAccountId may be null (unassigned card method). forUpdate locks the expense row. */
    record CardExpense(long id, LocalDate date, BigDecimal effective, Long resolvedFinancialAccountId, boolean paid) {
    }

    Optional<CardExpense> cardExpense(long accountId, long expenseId, boolean forUpdate);

    /** True when the expense is also referenced as money lent (EF-09 receivable movement) - informative. */
    boolean expenseReferencedAsLent(long accountId, long expenseId);

    // ------------------------------------------------------------------------------------------------ reconciliations
    record ReconciliationRow(long id, long financialAccountId, long statementId, String comparisonJson, String causesJson, BigDecimal totalDifference, BigDecimal explainedAmount, BigDecimal unexplained,
                             String movementsHash, String completeness, String limitationsJson, String status, String note, Instant createdAt, String requestHash) {
    }

    ReconciliationRow insertReconciliation(long accountId, long financialAccountId, long statementId, String comparisonJson, String causesJson, BigDecimal totalDifference, BigDecimal explained,
                                           BigDecimal unexplained, String movementsHash, String completeness, String limitationsJson, String status, String note, String key, String requestHash, Long by);

    Optional<ReconciliationRow> reconciliationByKey(long accountId, String key);

    List<ReconciliationRow> listReconciliations(long accountId, long financialAccountId, long statementId);
}
