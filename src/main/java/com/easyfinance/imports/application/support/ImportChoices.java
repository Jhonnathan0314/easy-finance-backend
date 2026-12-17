package com.easyfinance.imports.application.support;

import java.util.Map;

/** Listas cerradas compartidas entre importadores. */
public final class ImportChoices {

    private ImportChoices() {
    }

    /** Estado de registros de ledger (ingresos, gastos, deudas): vacío = ACTIVE; un CANCELLED nunca pasa a ACTIVE. */
    public static final Map<String, String> LEDGER_STATUS = RowReader.choices(
            "ACTIVO", "ACTIVE", "ACTIVE", "ACTIVE",
            "ANULADO", "CANCELLED", "CANCELADO", "CANCELLED", "CANCELLED", "CANCELLED");

    public static final Map<String, String> YES_NO = RowReader.choices("SI", "SI", "SÍ", "SI", "NO", "NO", "TRUE", "SI", "FALSE", "NO", "1", "SI", "0", "NO");
}
