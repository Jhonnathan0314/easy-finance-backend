package com.easyfinance.receivables.application.port.out;

import com.easyfinance.receivables.application.response.ReceivableResponses.SummaryResponse;
import com.easyfinance.receivables.domain.CancelKind;
import com.easyfinance.receivables.domain.CounterpartyRecord;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.LedgerMath;
import com.easyfinance.receivables.domain.MovementRecord;
import com.easyfinance.receivables.domain.ReceivableRecord;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.receivables.domain.TermsRecord;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Outbound ports of the receivables module. All writes require an active transaction and run in the caller's transaction. */
public final class ReceivableRepositoryPorts {

    private ReceivableRepositoryPorts() {
    }

    public interface CounterpartyRepositoryPort {
        CounterpartyRecord insert(CounterpartyRecord counterparty, Long userId);

        Optional<CounterpartyRecord> find(Long accountId, Long id);

        /** {@code SELECT ... FOR UPDATE}. */
        Optional<CounterpartyRecord> lockForUpdate(Long accountId, Long id);

        /** {@code SELECT ... FOR SHARE}: conflicts with the row updates of a deactivation, so creation and deactivation serialize. */
        Optional<CounterpartyRecord> lockForShare(Long accountId, Long id);

        List<CounterpartyRecord> list(Long accountId, CounterpartyStatus status);

        boolean existsActiveName(Long accountId, String normalizedName, Long excludeId);

        long countActiveReceivables(Long accountId, Long counterpartyId);

        void update(CounterpartyRecord counterparty, Long userId);
    }

    public record ReceivableFilter(Long accountId, ReceivableState state, Long counterpartyId, String sort, boolean descending, int page, int size) {
    }

    public record RowPage<T>(List<T> items, long total) {
    }

    public interface ReceivableRepositoryPort {
        ReceivableRecord insert(ReceivableRecord receivable, Long userId);

        Optional<ReceivableRecord> find(Long accountId, Long id);

        /** {@code SELECT ... FOR UPDATE}: serializes every write of a receivable. */
        Optional<ReceivableRecord> lockForUpdate(Long accountId, Long id);

        /** Writes the aggregates, the derived state and {@code ledger_revision + 1} in ONE statement (the CHECKs are immediate). */
        void updateLedger(Long accountId, Long id, LedgerMath.Aggregates aggregates, ReceivableState state, Long userId);

        void updateMetadata(ReceivableRecord receivable, Long userId);

        void markCancelled(Long accountId, Long id, String reason, Long userId);

        RowPage<ReceivableRecord> list(ReceivableFilter filter);

        String counterpartyName(Long accountId, Long counterpartyId);

        java.util.Map<Long, String> counterpartyNames(Long accountId, java.util.Collection<Long> ids);
    }

    public interface MovementRepositoryPort {
        MovementRecord insert(MovementRecord movement, Long userId);

        Optional<MovementRecord> find(Long accountId, Long receivableId, Long id);

        /** Every movement of the receivable (active and cancelled), oldest first. */
        List<MovementRecord> findAll(Long accountId, Long receivableId);

        List<MovementRecord> findActive(Long accountId, Long receivableId);

        /** Sets CANCELLED with {@code cancelled_at = NOW()} (the transaction timestamp the replacement guard compares against). */
        void cancel(Long accountId, Long id, CancelKind kind, String reason, Long userId);
    }

    public interface TermsRepositoryPort {
        TermsRecord insert(TermsRecord terms, Long userId);

        Optional<TermsRecord> find(Long accountId, Long receivableId, Long id);

        List<TermsRecord> findAll(Long accountId, Long receivableId);

        /** Highest registration number used so far (0 when none). Only meaningful while the receivable row is locked. */
        int maxVersionNumber(Long receivableId);

        /** Voids with {@code voided_at = NOW()}. */
        void voidVersion(Long accountId, Long id, String reason, Long userId);
    }

    public record IdempotencyClaim(Long id, boolean replay, String requestHash, ResourceType resourceType, Long resourceId) {
    }

    public interface IdempotencyPort {
        /** Inserts the claim; empty when the key already exists (the insert waits for a concurrent transaction to finish first). */
        Optional<Long> tryInsert(Long accountId, IdempotentOperation operation, String key, String requestHash, Long userId);

        Optional<IdempotencyClaim> find(Long accountId, IdempotentOperation operation, String key);

        void complete(Long claimId, ResourceType type, Long resourceId);
    }

    public interface ReferencePort {
        boolean participantActiveInAccount(Long accountId, Long participantId);

        boolean paymentMethodActiveInAccount(Long accountId, Long paymentMethodId);

        boolean expenseExistsInAccount(Long accountId, Long expenseId);

        boolean incomeExistsInAccount(Long accountId, Long incomeId);
    }

    public interface SummaryQueryPort {
        SummaryResponse summary(Long accountId, LocalDate from, LocalDate to, java.time.Instant generatedAt);
    }
}
