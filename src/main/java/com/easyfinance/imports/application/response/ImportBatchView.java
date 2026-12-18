package com.easyfinance.imports.application.response;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Contrato unificado de lote de importación (los 6 tipos). */
public record ImportBatchView(
        Long batchId,
        String importType,
        String status,
        String fileName,
        String fileSha256,
        Instant createdAt,
        Instant expiresAt,
        int totalRows,
        int validRows,
        int invalidRows,
        int possibleDuplicateRows,
        AlreadyImported alreadyImported,
        List<RowView> rows,
        Result result
) {
    public record AlreadyImported(Long batchId, Instant confirmedAt) {
    }

    public record RowView(int rowNumber, boolean valid, List<ErrorView> errors, List<WarningView> warnings, Map<String, String> values) {
    }

    public record ErrorView(String column, String code, String message) {
    }

    public record WarningView(String code, String message) {
    }

    /** imported = filas importadas; omitted = filas inválidas desde la vista previa omitidas por omitInvalidRows=true; rejected = filas válidas en la vista previa que dejaron de serlo al revalidar en el confirm (también omitidas solo con omitInvalidRows=true). */
    public record Result(int imported, int omitted, int rejected) {
    }
}
