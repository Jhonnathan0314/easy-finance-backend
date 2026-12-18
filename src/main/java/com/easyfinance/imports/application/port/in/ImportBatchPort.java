package com.easyfinance.imports.application.port.in;

import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.application.response.TemplateFile;
import com.easyfinance.imports.domain.model.ImportType;

public interface ImportBatchPort {

    record PreviewCommand(Long accountId, ImportType type, String fileName, long sizeBytes, byte[] content) {
    }

    record ConfirmCommand(Long accountId, ImportType type, Long batchId, boolean acceptPossibleDuplicates, boolean omitInvalidRows, String idempotencyKey) {
    }

    TemplateFile template(Long accountId, ImportType type);

    /** Analiza el archivo y persiste un lote PREVIEW. No crea ningún registro financiero. */
    ImportBatchView preview(PreviewCommand command);

    /** Re-analiza el archivo almacenado y crea los registros en una sola transacción bajo el bloqueo de escritura de la cuenta. */
    ImportBatchView confirm(ConfirmCommand command);

    ImportBatchView get(Long accountId, ImportType type, Long batchId);
}
