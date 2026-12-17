package com.easyfinance.imports.application.template;

import java.util.List;

/** Qué hoja y qué columnas debe leer el lector de archivos. {@code legacySheetNames}: nombres de la hoja de datos en plantillas anteriores. */
public record TableSpec(List<ColumnSpec> columns, List<String> legacySheetNames) {
}
