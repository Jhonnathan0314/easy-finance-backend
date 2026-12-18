package com.easyfinance.imports.application.template;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tabla leída del archivo: columnas encontradas (por clave de {@link ColumnSpec}) y filas con datos. */
public record ImportTable(Set<String> presentColumns, List<Row> rows) {

    public record Row(int rowNumber, Map<String, Cell> cells) {
    }

    /**
     * @param text          texto legible de la celda (fechas ISO, números sin formato regional)
     * @param percentFormat la celda numérica tiene formato de porcentaje
     */
    public record Cell(Type type, String text, BigDecimal number, LocalDate date, boolean percentFormat) {
        public enum Type { BLANK, TEXT, NUMBER, DATE, BOOLEAN, FORMULA, ERROR }

        public static final Cell BLANK = new Cell(Type.BLANK, "", null, null, false);

        public boolean blank() {
            return type == Type.BLANK || (type == Type.TEXT && text.isBlank());
        }
    }
}
