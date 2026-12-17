package com.easyfinance.imports.application.template;

import java.util.List;
import java.util.Map;

/**
 * Contenido completo de una plantilla: hojas «Instrucciones», «Plantilla» (cabeceras, sin filas), «Ejemplo» y «Valores»
 * (oculta, con los catálogos vigentes de la cuenta).
 */
public record TemplateSpec(
        String fileName,
        String title,
        List<String> instructions,
        List<ColumnSpec> columns,
        List<List<String>> exampleRows,
        Map<String, List<String>> catalogs
) {
}
