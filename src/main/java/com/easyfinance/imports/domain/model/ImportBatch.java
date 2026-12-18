package com.easyfinance.imports.domain.model;

import java.time.Instant;

/** Lote de importación persistido. {@code fileBytes} se anula al confirmar o expirar (no se retienen archivos). */
public record ImportBatch(
        Long id,
        Long accountId,
        ImportType type,
        String fileName,
        String fileSha256,
        ImportBatchStatus status,
        byte[] fileBytes,
        Long createdBy,
        Instant createdAt,
        Instant expiresAt,
        Instant confirmedAt,
        Long confirmedBy,
        String idempotencyKey,
        String requestHash,
        int totalRows,
        int validRows,
        int invalidRows,
        int possibleDuplicateRows,
        String previewRowsJson,
        String resultJson
) {
}
