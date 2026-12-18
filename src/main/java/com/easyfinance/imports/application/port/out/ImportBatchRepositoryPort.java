package com.easyfinance.imports.application.port.out;

import com.easyfinance.imports.domain.model.ImportBatch;
import com.easyfinance.imports.domain.model.ImportType;

import java.time.Instant;
import java.util.Optional;

public interface ImportBatchRepositoryPort {

    record ConfirmedRef(Long batchId, Instant confirmedAt) {
    }

    ImportBatch insert(ImportBatch batch);

    Optional<ImportBatch> find(Long accountId, ImportType type, Long batchId);

    /** Bloqueo de fila: serializa confirmaciones concurrentes del mismo lote. */
    Optional<ImportBatch> findForUpdate(Long accountId, ImportType type, Long batchId);

    Optional<ConfirmedRef> findConfirmedByHash(Long accountId, ImportType type, String fileSha256, Long excludingBatchId);

    boolean idempotencyKeyUsedByOtherBatch(Long accountId, String idempotencyKey, Long batchId);

    /** Pasa el lote a CONFIRMED, guarda resultado, clave y hash de petición y descarta los bytes del archivo. */
    void markConfirmed(Long batchId, Instant confirmedAt, Long confirmedBy, String idempotencyKey, String requestHash, String resultJson);

    /** PREVIEW caducados -> EXPIRED (sin bytes ni filas). Devuelve cuántos. */
    int expirePreviews(Instant now);

    /** Elimina lotes EXPIRED anteriores al umbral. Devuelve cuántos. */
    int deleteExpiredBefore(Instant threshold);
}
