package com.easyfinance.liquidity.application.port.out;

import com.easyfinance.liquidity.domain.FinancialAccountKind;
import com.easyfinance.liquidity.domain.ReconciliationRules.MovementKey;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Persistence of the liquidity module. Every method is account-scoped (composite FKs on the schema side). Writers run inside the caller's transaction. */
public interface LiquidityRepositoryPort {

    // ------------------------------------------------------------------------------------------------ locks (order: account row FOR SHARE -> idempotency key -> financial account rows by id)
    void lockIdempotencyKey(long accountId, String scope, String key);

    /** FOR UPDATE, ascending id. */
    void lockFinancialAccounts(long accountId, Collection<Long> ids);

    void lockFinancialAccountShared(long accountId, long id);

    void lockPaymentMethod(long accountId, long paymentMethodId);

    // ------------------------------------------------------------------------------------------------ financial accounts
    record FaRow(long id, long accountId, String name, FinancialAccountKind kind, Long ownerParticipantId, String status, Instant createdAt, Instant updatedAt) {
    }

    FaRow insertFinancialAccount(long accountId, String name, String normalizedName, FinancialAccountKind kind, Long ownerParticipantId, Long by);

    Optional<FaRow> findFinancialAccount(long accountId, long id);

    List<FaRow> listFinancialAccounts(long accountId, String status, FinancialAccountKind kind);

    FaRow updateFinancialAccount(long accountId, long id, String name, String normalizedName, Long ownerParticipantId, String status, Long by);

    boolean isActiveMember(long accountId, long participantId);

    boolean activeNameExists(long accountId, String normalizedName, Long exceptId);

    int countOpenLinks(long accountId, long financialAccountId);

    int countOpenReconciliations(long accountId, long financialAccountId);

    // ------------------------------------------------------------------------------------------------ opening balances
    record OpeningRow(long id, long financialAccountId, LocalDate balanceDate, BigDecimal amount, String note, String status, Instant createdAt, String requestHash) {
    }

    Optional<OpeningRow> activeOpening(long accountId, long financialAccountId);

    Map<Long, OpeningRow> activeOpenings(long accountId);

    Optional<OpeningRow> openingByKey(long accountId, String key);

    OpeningRow insertOpening(long accountId, long financialAccountId, LocalDate balanceDate, BigDecimal amount, String note, String key, String requestHash, Long by);

    void cancelOpening(long accountId, long openingId, Long by);

    int countActiveTransfersBetween(long accountId, long financialAccountId, LocalDate afterExclusive, LocalDate toInclusive);

    // ------------------------------------------------------------------------------------------------ payment method links
    record PmRow(long id, String name, String type, String status) {
    }

    record LinkRow(long id, long paymentMethodId, long financialAccountId, LocalDate effectiveFrom, LocalDate effectiveTo, String status, boolean backdated, Instant createdAt) {
    }

    Optional<PmRow> findPaymentMethod(long accountId, long paymentMethodId);

    Optional<LinkRow> openLink(long accountId, long paymentMethodId);

    List<LinkRow> linkHistory(long accountId, long paymentMethodId);

    LinkRow insertLink(long accountId, long paymentMethodId, long financialAccountId, LocalDate effectiveFrom, boolean backdated, Long by);

    void closeLink(long accountId, long linkId, LocalDate effectiveTo, Long by);

    // ------------------------------------------------------------------------------------------------ movements (views)
    /** domain: "LIQUIDITY" (v_liquidity_movements) or "CARD" (v_card_liability_movements). Sums of signed amounts by source type for dates in (after, to]. */
    Map<String, BigDecimal> totals(long accountId, long financialAccountId, String domain, LocalDate afterExclusive, LocalDate toInclusive);

    /** Per financial account (only those with an ACTIVE opening): totals by source type for movements dated after ITS opening date up to {@code to}. */
    Map<Long, Map<String, BigDecimal>> totalsPerAccount(long accountId, String domain, LocalDate toInclusive);

    List<MovementKey> movementKeys(long accountId, long financialAccountId, String domain, LocalDate afterExclusive, LocalDate toInclusive);

    record UnassignedAgg(long count, BigDecimal net, BigDecimal inflows, BigDecimal outflows) {
    }

    UnassignedAgg unassigned(long accountId, String domain, LocalDate afterExclusive, LocalDate toInclusive);

    record UnassignedRow(LocalDate date, String domain, String sourceType, long sourceId, String description, BigDecimal signedAmount, Long paymentMethodId) {
    }

    List<UnassignedRow> unassignedRows(long accountId, LocalDate afterExclusive, LocalDate toInclusive, int limit);

    record LedgerRow(LocalDate date, String sourceType, long sourceId, String description, BigDecimal signedAmount, BigDecimal runningBalance, Long paymentMethodId) {
    }

    record LedgerSlice(List<LedgerRow> rows, long total) {
    }

    /** Ledger of the account in (opening, to] with a running balance from the opening amount, filtered to [from, to] and paginated. */
    LedgerSlice ledger(long accountId, long financialAccountId, String domain, BigDecimal openingAmount, LocalDate afterExclusive, LocalDate from, LocalDate to, int page, int size);

    /** Unassigned movements (no financial account) grouped by source type, for the completeness limitations. domain: LIQUIDITY or CARD. */
    record UnassignedGroup(String sourceType, long count, BigDecimal net) {
    }

    List<UnassignedGroup> unassignedBySource(long accountId, String domain, LocalDate afterExclusive, LocalDate toInclusive);

    /**
     * Financing / lending movements the balances cannot place (EF-09 completeness). undated: capital movements of debts WITHOUT cash effect and without a declared reason
     * that may belong after the cutoff (dated after it, or an additional disbursement without any date); unresolvedReferences: movements that declare "already recorded
     * elsewhere" whose referenced expense / income does not exist or is not ACTIVE (dated after the cutoff).
     */
    record FinancingGaps(long undatedCount, BigDecimal undatedAmount, long unresolvedReferenceCount, BigDecimal unresolvedReferenceAmount) {
    }

    FinancingGaps financingGaps(long accountId, LocalDate afterExclusive, LocalDate toInclusive);

    // ------------------------------------------------------------------------------------------------ data quality
    record UnlinkedMethodRow(long id, String name, String type) {
    }

    List<UnlinkedMethodRow> unlinkedPaymentMethods(long accountId);

    record IncomeAgg(long count, BigDecimal amount) {
    }

    IncomeAgg incomesWithoutDestination(long accountId, LocalDate afterExclusive, LocalDate toInclusive);

    record WithdrawalCandidate(long expenseId, LocalDate date, BigDecimal amount, String description, long paymentMethodId, String paymentMethodType) {
    }

    List<WithdrawalCandidate> expenseCandidates(long accountId, LocalDate afterExclusive, LocalDate toInclusive);

    // ------------------------------------------------------------------------------------------------ transfers
    record TransferRow(long id, long fromId, long toId, BigDecimal amount, LocalDate date, String kind, String subtype, String description, String status, String cancelReason,
                       Instant createdAt, String requestHash) {
    }

    TransferRow insertTransfer(long accountId, long fromId, long toId, BigDecimal amount, LocalDate date, String kind, String subtype, String description, String key, String requestHash, Long by);

    Optional<TransferRow> findTransfer(long accountId, long id);

    Optional<TransferRow> transferByKey(long accountId, String key);

    List<TransferRow> listTransfers(long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status, int page, int size);

    long countTransfers(long accountId, LocalDate from, LocalDate to, Long financialAccountId, String kind, String status);

    void cancelTransfer(long accountId, long id, String reason, Long by);

    // ------------------------------------------------------------------------------------------------ reconciliations
    record ReconRow(long id, long financialAccountId, LocalDate asOf, BigDecimal declared, BigDecimal computed, BigDecimal difference, long unassignedCount, BigDecimal unassignedAmount,
                    String movementsHash, String planHash, String completeness, String structuralJson, String dataJson, String limitationsJson, String status, String causeCode, String note,
                    Instant createdAt, String requestHash) {
    }

    ReconRow insertReconciliation(long accountId, long financialAccountId, LocalDate asOf, BigDecimal declared, BigDecimal computed, long unassignedCount, BigDecimal unassignedAmount,
                                  String movementsHash, String planHash, String completeness, String structuralJson, String dataJson, String limitationsJson, String status, String key, String requestHash, Long by);

    Optional<ReconRow> findReconciliation(long accountId, long financialAccountId, long id);

    Optional<ReconRow> reconciliationByKey(long accountId, String key);

    List<ReconRow> listReconciliations(long accountId, long financialAccountId);

    void explainReconciliation(long accountId, long id, String cause, String note, Long by);

    void cancelReconciliation(long accountId, long id, String reason, Long by);
}
