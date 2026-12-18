package com.easyfinance.imports.application.port.out;

import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TableSpec;

public interface ImportSheetReaderPort {

    /**
     * Lee la hoja de datos resolviendo las columnas por nombre normalizado. Lanza {@code IMPORT_TEMPLATE_INVALID} si falta una
     * cabecera obligatoria o el libro no es legible, e {@code IMPORT_ROW_LIMIT_EXCEEDED} si hay más de {@code maxRows} filas con datos.
     */
    ImportTable read(byte[] content, TableSpec spec, int maxRows);
}
