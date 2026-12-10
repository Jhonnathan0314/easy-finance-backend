package com.easyfinance.imports.infrastructure.excel;

import java.util.List;

/**
 * Single definition of the annual budget workbook columns, in the order the downloadable template uses.
 * The parser resolves columns by header name, so templates generated before "Estado" was added (and exports,
 * which place "Participante" before "Estado") keep importing. Estado is informational and ignored on import.
 */
final class AnnualBudgetTemplateColumns {

    static final String YEAR = "Año";
    static final String MONTH = "Mes";
    static final String BUDGET_NAME = "NombrePresupuesto";
    static final String CATEGORY = "Categoria";
    static final String SUB_BUDGET_NAME = "NombreSubpresupuesto";
    static final String VALUE = "Valor";
    static final String STATUS = "Estado";
    static final String PARTICIPANT = "Participante";

    /** Current template order. Do not reorder: existing users rely on it. */
    static final List<String> ORDERED = List.of(YEAR, MONTH, BUDGET_NAME, CATEGORY, SUB_BUDGET_NAME, VALUE, STATUS, PARTICIPANT);

    private AnnualBudgetTemplateColumns() {
    }

    static int indexOf(String header) {
        int index = ORDERED.indexOf(header);
        if (index < 0) {
            throw new IllegalArgumentException("Unknown annual budget column: " + header);
        }
        return index;
    }
}
