package com.easyfinance.exports;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lectura de un xlsx generado, para las aserciones: filas como mapas encabezado -> valor (LocalDate, BigDecimal o String; celda vacía = null). */
final class XlsxBook implements AutoCloseable {

    private final XSSFWorkbook wb;

    XlsxBook(byte[] bytes) throws IOException {
        this.wb = new XSSFWorkbook(new ByteArrayInputStream(bytes));
    }

    List<String> sheetNames() {
        List<String> names = new ArrayList<>();
        wb.forEach(s -> names.add(s.getSheetName()));
        return names;
    }

    XSSFSheet sheet(String name) {
        Sheet s = wb.getSheet(name);
        if (s == null) {
            throw new AssertionError("Falta la hoja «" + name + "»; hojas: " + sheetNames());
        }
        return (XSSFSheet) s;
    }

    List<Map<String, Object>> rows(String name) {
        Sheet sheet = sheet(name);
        Row header = sheet.getRow(0);
        List<String> headers = new ArrayList<>();
        for (Cell c : header) {
            headers.add(c.getStringCellValue());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int r = 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < headers.size(); i++) {
                m.put(headers.get(i), value(row.getCell(i)));
            }
            out.add(m);
        }
        return out;
    }

    static Object value(Cell c) {
        if (c == null || c.getCellType() == CellType.BLANK) {
            return null;
        }
        return switch (c.getCellType()) {
            case NUMERIC -> DateUtil.isCellDateFormatted(c) ? (Object) c.getLocalDateTimeCellValue().toLocalDate() : BigDecimal.valueOf(c.getNumericCellValue());
            case BOOLEAN -> c.getBooleanCellValue();
            default -> c.getStringCellValue();
        };
    }

    /** Fila del Resumen cuya primera columna es {@code label}: [valor, fiabilidad, nota]. */
    Map<String, Object> summary(String label) {
        Sheet s = wb.getSheet("Resumen");
        for (Row row : s) {
            Object first = value(row.getCell(0));
            if (label.equals(first)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("valor", value(row.getCell(1)));
                m.put("fiabilidad", value(row.getCell(2)));
                m.put("nota", value(row.getCell(3)));
                return m;
            }
        }
        throw new AssertionError("Falta la línea «" + label + "» en el Resumen");
    }

    /** Todo el texto del libro (para buscar datos que NO deben estar). */
    String allText() {
        StringBuilder sb = new StringBuilder();
        for (Sheet s : wb) {
            for (Row r : s) {
                for (Cell c : r) {
                    Object v = value(c);
                    if (v != null) {
                        sb.append(v).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    static LocalDate date(Object o) {
        return (LocalDate) o;
    }

    @Override
    public void close() throws IOException {
        wb.close();
    }
}
