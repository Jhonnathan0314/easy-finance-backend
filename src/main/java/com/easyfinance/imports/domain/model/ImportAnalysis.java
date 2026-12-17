package com.easyfinance.imports.domain.model;

import java.util.List;

/** Filas analizadas más un contexto opcional del manejador (p. ej. año y nombre del presupuesto anual). */
public record ImportAnalysis(List<AnalyzedRow> rows, Object context) {

    public long validCount() {
        return rows.stream().filter(AnalyzedRow::valid).count();
    }

    public long invalidCount() {
        return rows.size() - validCount();
    }

    public long possibleDuplicateCount() {
        return rows.stream().filter(AnalyzedRow::possibleDuplicate).count();
    }
}
