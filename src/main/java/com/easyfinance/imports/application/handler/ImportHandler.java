package com.easyfinance.imports.application.handler;

import com.easyfinance.imports.application.ImportContext;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TableSpec;
import com.easyfinance.imports.application.template.TemplateSpec;
import com.easyfinance.imports.domain.model.AnalyzedRow;
import com.easyfinance.imports.domain.model.ImportAnalysis;
import com.easyfinance.imports.domain.model.ImportType;

import java.util.List;
import java.util.Map;

/**
 * Lógica específica de un tipo de importación. El motor ({@code ImportBatchUseCase}) se ocupa de autorización, archivo,
 * lote, duplicado de archivo, idempotencia, bloqueo, transacción y auditoría. Los manejadores reutilizan los casos de uso
 * existentes de los demás módulos sin modificarlos.
 */
public interface ImportHandler {

    ImportType type();

    TableSpec tableSpec();

    /** Plantilla con los catálogos vigentes de la cuenta. */
    TemplateSpec template(ImportContext ctx);

    /** Solo lectura: valida y detecta posibles duplicados. No crea registros financieros. */
    ImportAnalysis analyze(ImportContext ctx, ImportTable table);

    /** Crea los registros de las filas válidas indicadas, dentro de la transacción del confirm. */
    Execution execute(ImportContext ctx, ImportAnalysis analysis, List<AnalyzedRow> rows);

    /** @param details datos no sensibles para la auditoría (p. ej. ids creados). */
    record Execution(int created, Map<String, Object> details) {
        public static Execution of(int created) {
            return new Execution(created, Map.of());
        }
    }
}
