package com.easyfinance.imports.domain.model;

import java.util.List;
import java.util.Map;

/**
 * Resultado de analizar una fila del archivo. {@code values} son las columnas de la plantilla en orden y ya legibles;
 * {@code payload} es el estado validado que el manejador necesita para ejecutar (no se serializa).
 */
public record AnalyzedRow(
        int rowNumber,
        List<ImportIssue> errors,
        List<ImportWarning> warnings,
        Map<String, String> values,
        Object payload
) {
    public boolean valid() {
        return errors.isEmpty();
    }

    public boolean possibleDuplicate() {
        return valid() && warnings.stream().anyMatch(w -> ImportWarning.POSSIBLE_DUPLICATE.equals(w.code()));
    }
}
