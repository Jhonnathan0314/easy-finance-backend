package com.easyfinance.imports.infrastructure.excel;

import com.easyfinance.imports.application.port.out.ImportSheetReaderPort;
import com.easyfinance.imports.application.template.ColumnSpec;
import com.easyfinance.imports.application.template.ImportTable;
import com.easyfinance.imports.application.template.TableSpec;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Lee la hoja de datos resolviendo las columnas POR NOMBRE normalizado (cabecera actual o alias de plantillas anteriores), nunca por posición.
 * Prefiere la hoja «Plantilla»; si no existe (plantillas anteriores) usa la hoja de datos histórica o la primera.
 */
@Component
public class PoiImportSheetReader implements ImportSheetReaderPort {

    static final String DATA_SHEET = "Plantilla";
    private static final Set<String> AUXILIARY_SHEETS = Set.of("instrucciones", "ejemplo", "valores");
    private static final int HEADER_SEARCH_ROWS = 10;

    @Override
    public ImportTable read(byte[] content, TableSpec spec, int maxRows) {
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            Sheet sheet = dataSheet(workbook, spec);
            DataFormatter formatter = new DataFormatter();
            Map<String, ColumnSpec> byAlias = aliasIndex(spec);
            int headerIndex = -1;
            Map<String, Integer> columns = Map.of();
            for (int i = sheet.getFirstRowNum(); i <= Math.min(sheet.getLastRowNum(), sheet.getFirstRowNum() + HEADER_SEARCH_ROWS); i++) {
                Row candidate = sheet.getRow(i);
                if (candidate == null) {
                    continue;
                }
                Map<String, Integer> found = resolve(candidate, byAlias, formatter);
                if (found.size() >= Math.min(2, spec.columns().size())) {
                    headerIndex = i;
                    columns = found;
                    break;
                }
            }
            if (headerIndex < 0) {
                throw new BusinessRuleViolationException("IMPORT_TEMPLATE_INVALID",
                        "No se encontró la fila de cabeceras en la hoja «" + sheet.getSheetName() + "». Use la plantilla descargada sin cambiar las cabeceras.");
            }
            final Map<String, Integer> resolved = columns;
            List<String> missing = spec.columns().stream().filter(c -> c.required() && !resolved.containsKey(c.key())).map(ColumnSpec::header).toList();
            if (!missing.isEmpty()) {
                throw new BusinessRuleViolationException("IMPORT_TEMPLATE_INVALID",
                        "Falta la cabecera obligatoria " + missing.stream().map(h -> "«" + h + "»").collect(Collectors.joining(", "))
                                + " en la hoja «" + sheet.getSheetName() + "». No cambie ni borre las cabeceras de la plantilla.");
            }
            List<ImportTable.Row> rows = new ArrayList<>();
            for (Row row : sheet) {
                if (row.getRowNum() <= headerIndex || blank(row, formatter)) {
                    continue;
                }
                if (rows.size() >= maxRows) {
                    throw new BusinessRuleViolationException("IMPORT_ROW_LIMIT_EXCEEDED", "El archivo supera el máximo de " + maxRows + " filas con datos por importación.");
                }
                Map<String, ImportTable.Cell> cells = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> column : columns.entrySet()) {
                    cells.put(column.getKey(), convert(row.getCell(column.getValue()), formatter));
                }
                rows.add(new ImportTable.Row(row.getRowNum() + 1, cells));
            }
            return new ImportTable(columns.keySet(), rows);
        } catch (BusinessRuleViolationException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BusinessRuleViolationException("IMPORT_TEMPLATE_INVALID", "El archivo no se pudo leer como libro de Excel.", ex);
        }
    }

    private static Sheet dataSheet(Workbook workbook, TableSpec spec) {
        Sheet sheet = workbook.getSheet(DATA_SHEET);
        if (sheet == null) {
            for (String legacy : spec.legacySheetNames()) {
                sheet = workbook.getSheet(legacy);
                if (sheet != null) {
                    break;
                }
            }
        }
        if (sheet == null) {
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                if (!AUXILIARY_SHEETS.contains(HeaderNormalizer.normalize(workbook.getSheetName(i))) && !workbook.isSheetHidden(i)) {
                    sheet = workbook.getSheetAt(i);
                    break;
                }
            }
        }
        if (sheet == null) {
            throw new BusinessRuleViolationException("IMPORT_TEMPLATE_INVALID", "El libro no tiene la hoja «" + DATA_SHEET + "» de la plantilla.");
        }
        return sheet;
    }

    private static Map<String, ColumnSpec> aliasIndex(TableSpec spec) {
        Map<String, ColumnSpec> index = new HashMap<>();
        for (ColumnSpec column : spec.columns()) {
            index.putIfAbsent(HeaderNormalizer.normalize(column.header()), column);
            for (String alias : column.aliases()) {
                index.putIfAbsent(HeaderNormalizer.normalize(alias), column);
            }
        }
        return index;
    }

    private static Map<String, Integer> resolve(Row header, Map<String, ColumnSpec> byAlias, DataFormatter formatter) {
        Map<String, Integer> columns = new LinkedHashMap<>();
        Set<Integer> used = new HashSet<>();
        for (Cell cell : header) {
            ColumnSpec column = byAlias.get(HeaderNormalizer.normalize(formatter.formatCellValue(cell)));
            if (column != null && !columns.containsKey(column.key()) && used.add(cell.getColumnIndex())) {
                columns.put(column.key(), cell.getColumnIndex());
            }
        }
        return columns;
    }

    private static boolean blank(Row row, DataFormatter formatter) {
        for (Cell cell : row) {
            if (cell.getCellType() == CellType.FORMULA || !formatter.formatCellValue(cell).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private static ImportTable.Cell convert(Cell cell, DataFormatter formatter) {
        if (cell == null) {
            return ImportTable.Cell.BLANK;
        }
        return switch (cell.getCellType()) {
            case BLANK, _NONE -> ImportTable.Cell.BLANK;
            case STRING -> new ImportTable.Cell(ImportTable.Cell.Type.TEXT, cell.getStringCellValue(), null, null, false);
            case BOOLEAN -> new ImportTable.Cell(ImportTable.Cell.Type.BOOLEAN, cell.getBooleanCellValue() ? "TRUE" : "FALSE", null, null, false);
            case FORMULA -> new ImportTable.Cell(ImportTable.Cell.Type.FORMULA, "", null, null, false);
            case ERROR -> new ImportTable.Cell(ImportTable.Cell.Type.ERROR, "", null, null, false);
            case NUMERIC -> numeric(cell, formatter);
        };
    }

    private static ImportTable.Cell numeric(Cell cell, DataFormatter formatter) {
        if (DateUtil.isCellDateFormatted(cell)) {
            try {
                var date = cell.getLocalDateTimeCellValue().toLocalDate();
                return new ImportTable.Cell(ImportTable.Cell.Type.DATE, date.toString(), null, date, false);
            } catch (RuntimeException ex) {
                // fecha no representable: se trata como número y la validación de la fila informará el error
            }
        }
        BigDecimal number = BigDecimal.valueOf(cell.getNumericCellValue());
        String format = cell.getCellStyle() == null ? null : cell.getCellStyle().getDataFormatString();
        boolean percent = format != null && format.contains("%");
        return new ImportTable.Cell(ImportTable.Cell.Type.NUMBER, number.stripTrailingZeros().toPlainString(), number, null, percent);
    }
}
