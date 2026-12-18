package com.easyfinance.imports.application.support;

import com.easyfinance.imports.application.template.ColumnSpec;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.domain.model.ImportIssue;
import com.easyfinance.imports.domain.model.ImportWarning;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Lee las celdas de una fila por clave de columna, acumulando errores en español con fila, columna y motivo, y los
 * valores legibles en el orden de la plantilla.
 */
public final class RowReader {

    private final ImportTable.Row row;
    private final Map<String, ColumnSpec> specs;
    private final List<ImportIssue> errors = new ArrayList<>();
    private final List<ImportWarning> warnings = new ArrayList<>();
    private final Map<String, String> values = new LinkedHashMap<>();

    public RowReader(ImportTable.Row row, List<ColumnSpec> columns) {
        this.row = row;
        this.specs = columns.stream().collect(Collectors.toMap(ColumnSpec::key, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        columns.forEach(column -> values.put(column.header(), ""));
    }

    public int rowNumber() {
        return row.rowNumber();
    }

    public List<ImportIssue> errors() {
        return errors;
    }

    public List<ImportWarning> warnings() {
        return warnings;
    }

    public Map<String, String> values() {
        return values;
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    /** Sobrescribe el valor legible de una columna (p. ej. con el nombre canónico resuelto). */
    public void display(String key, String value) {
        values.put(specs.get(key).header(), value == null ? "" : value);
    }

    public void error(String key, String code, String reason) {
        String column = key == null ? null : specs.get(key).header();
        String where = column == null ? "Fila " + row.rowNumber() : "Fila " + row.rowNumber() + ", columna «" + column + "»";
        errors.add(new ImportIssue(column, code, where + ": " + reason));
    }

    public void warning(String code, String message) {
        warnings.add(new ImportWarning(code, "Fila " + row.rowNumber() + ": " + message));
    }

    private ImportTable.Cell cell(String key) {
        ImportTable.Cell cell = row.cells().get(key);
        return cell == null ? ImportTable.Cell.BLANK : cell;
    }

    public boolean isBlank(String key) {
        return cell(key).blank();
    }

    private boolean formula(String key, ImportTable.Cell cell) {
        if (cell.type() == ImportTable.Cell.Type.FORMULA) {
            error(key, "FORMULA_NOT_ALLOWED", "no se permiten fórmulas; escriba el valor directamente.");
            return true;
        }
        if (cell.type() == ImportTable.Cell.Type.ERROR) {
            error(key, "INVALID_VALUE", "la celda contiene un error de Excel.");
            return true;
        }
        return false;
    }

    /** Texto opcional (null si está vacío). */
    public String text(String key) {
        return text(key, false);
    }

    public String requiredText(String key) {
        return text(key, true);
    }

    private String text(String key, boolean required) {
        ImportTable.Cell cell = cell(key);
        if (formula(key, cell)) {
            return null;
        }
        if (cell.blank()) {
            if (required) {
                error(key, "REQUIRED", "es obligatoria; no puede estar vacía.");
            }
            return null;
        }
        String value = cell.text().trim();
        display(key, value);
        return value;
    }

    public LocalDate date(String key, boolean required) {
        ImportTable.Cell cell = cell(key);
        if (formula(key, cell)) {
            return null;
        }
        if (cell.blank()) {
            if (required) {
                error(key, "REQUIRED", "es obligatoria; use una fecha con formato aaaa-mm-dd.");
            }
            return null;
        }
        if (cell.type() == ImportTable.Cell.Type.DATE) {
            display(key, cell.date().toString());
            return cell.date();
        }
        try {
            LocalDate parsed = LocalDate.parse(cell.text().trim());
            display(key, parsed.toString());
            return parsed;
        } catch (RuntimeException ex) {
            display(key, cell.text());
            error(key, "INVALID_DATE", "«" + cell.text().trim() + "» no es una fecha válida; use aaaa-mm-dd (por ejemplo 2026-03-15).");
            return null;
        }
    }

    /** Número decimal estrictamente positivo. */
    public BigDecimal amount(String key, boolean required) {
        BigDecimal value = decimal(key, required, "INVALID_AMOUNT");
        if (value != null && value.signum() <= 0) {
            error(key, "INVALID_AMOUNT", "debe ser un número mayor que 0.");
            return null;
        }
        return value;
    }

    private BigDecimal decimal(String key, boolean required, String code) {
        ImportTable.Cell cell = cell(key);
        if (formula(key, cell)) {
            return null;
        }
        if (cell.blank()) {
            if (required) {
                error(key, "REQUIRED", "es obligatoria; escriba un número mayor que 0.");
            }
            return null;
        }
        try {
            BigDecimal value = cell.type() == ImportTable.Cell.Type.NUMBER ? cell.number() : new BigDecimal(cell.text().trim());
            display(key, value.stripTrailingZeros().toPlainString());
            return value;
        } catch (RuntimeException ex) {
            display(key, cell.text());
            error(key, code, "«" + cell.text().trim() + "» no es un número válido; use solo dígitos y punto decimal, sin separador de miles.");
            return null;
        }
    }

    public Integer integer(String key, boolean required, int min, int max) {
        BigDecimal value = decimal(key, required, "INVALID_NUMBER");
        if (value == null) {
            return null;
        }
        try {
            int number = value.intValueExact();
            if (number < min || number > max) {
                error(key, "INVALID_NUMBER", "debe estar entre " + min + " y " + max + ".");
                return null;
            }
            return number;
        } catch (ArithmeticException ex) {
            error(key, "INVALID_NUMBER", "debe ser un número entero.");
            return null;
        }
    }

    /**
     * Porcentaje como fracción (1 % = 0.01). Acepta «1,5%» o «1.5%» como texto, una celda con formato de porcentaje
     * (el valor ya es la fracción) o un número simple, que se interpreta en puntos porcentuales (1.5 = 1.5 %).
     */
    public BigDecimal percent(String key) {
        ImportTable.Cell cell = cell(key);
        if (formula(key, cell)) {
            return null;
        }
        if (cell.blank()) {
            return null;
        }
        try {
            BigDecimal fraction;
            if (cell.type() == ImportTable.Cell.Type.NUMBER) {
                fraction = cell.percentFormat() ? cell.number() : cell.number().movePointLeft(2);
            } else {
                String raw = cell.text().trim().replace(',', '.');
                boolean withSign = raw.endsWith("%");
                BigDecimal number = new BigDecimal(withSign ? raw.substring(0, raw.length() - 1).trim() : raw);
                fraction = number.movePointLeft(2);
            }
            display(key, fraction.movePointRight(2).stripTrailingZeros().toPlainString() + " %");
            return fraction;
        } catch (RuntimeException ex) {
            display(key, cell.text());
            error(key, "INVALID_NUMBER", "«" + cell.text().trim() + "» no es un porcentaje válido (ejemplo: 1.5% o 1.5).");
            return null;
        }
    }

    /** Valor de una lista cerrada; devuelve la coincidencia normalizada (sin tildes/mayúsculas) o null con error. */
    public String choice(String key, boolean required, Map<String, String> allowedByNormalized) {
        String raw = text(key, required);
        if (raw == null) {
            return null;
        }
        String found = allowedByNormalized.get(ImportText.normalize(raw).replace(" ", "").replace("_", ""));
        if (found == null) {
            error(key, "INVALID_VALUE", "«" + raw + "» no es válido; valores permitidos: " + String.join(", ", allowedByNormalized.values().stream().distinct().toList()) + ".");
        }
        return found;
    }

    /** Construye el mapa de alias normalizado -> valor canónico a partir de pares (alias, canónico). */
    public static Map<String, String> choices(String... aliasAndCanonical) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < aliasAndCanonical.length; i += 2) {
            map.put(ImportText.normalize(aliasAndCanonical[i]).replace(" ", "").replace("_", ""), aliasAndCanonical[i + 1]);
        }
        return map;
    }
}
