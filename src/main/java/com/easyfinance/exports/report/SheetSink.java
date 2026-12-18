package com.easyfinance.exports.report;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Hoja en streaming (SXSSF): encabezado con filtro automático, panel fijado y estilos COMPARTIDOS (uno por tipo de columna para todo el libro; nunca
 * un estilo por celda). Una hoja que llega al máximo de filas de Excel se trunca y queda marcada para avisarlo en el Resumen.
 */
final class SheetSink {

    /** Máximo de filas de datos por hoja (límite de Excel menos la fila de encabezado). */
    static final int MAX_DATA_ROWS = 1_048_575;

    /** Estilos compartidos de un libro. */
    static final class Styles {
        final CellStyle header;
        final CellStyle title;
        final CellStyle wrap;
        final CellStyle bold;
        private final Map<ColType, CellStyle> byType = new EnumMap<>(ColType.class);

        Styles(SXSSFWorkbook wb) {
            DataFormat fmt = wb.createDataFormat();
            Font hf = wb.createFont();
            hf.setBold(true);
            header = wb.createCellStyle();
            header.setFont(hf);
            header.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setAlignment(HorizontalAlignment.CENTER);
            header.setVerticalAlignment(VerticalAlignment.CENTER);
            header.setWrapText(true);
            Font tf = wb.createFont();
            tf.setBold(true);
            tf.setFontHeightInPoints((short) 14);
            title = wb.createCellStyle();
            title.setFont(tf);
            Font bf = wb.createFont();
            bf.setBold(true);
            bold = wb.createCellStyle();
            bold.setFont(bf);
            wrap = wb.createCellStyle();
            wrap.setWrapText(true);
            wrap.setVerticalAlignment(VerticalAlignment.TOP);
            byType.put(ColType.TEXT, wb.createCellStyle());
            CellStyle date = wb.createCellStyle();
            date.setDataFormat(fmt.getFormat("yyyy-mm-dd"));
            date.setAlignment(HorizontalAlignment.CENTER);
            byType.put(ColType.DATE, date);
            CellStyle money = wb.createCellStyle();
            money.setDataFormat(fmt.getFormat("\"$\" #,##0.00;[Red]-\"$\" #,##0.00"));
            byType.put(ColType.MONEY, money);
            CellStyle pct = wb.createCellStyle();
            pct.setDataFormat(fmt.getFormat("0.00%"));
            byType.put(ColType.PERCENT, pct);
            CellStyle integer = wb.createCellStyle();
            integer.setDataFormat(fmt.getFormat("#,##0"));
            byType.put(ColType.INT, integer);
            byType.put(ColType.ENUM, wb.createCellStyle());
        }

        CellStyle of(ColType type) {
            return byType.get(type);
        }
    }

    private final SXSSFSheet sheet;
    private final Styles styles;
    private final List<Col> cols;
    private final String name;
    private int nextRow = 0;
    private long dataRows = 0;
    private boolean truncated = false;

    SheetSink(SXSSFWorkbook wb, Styles styles, String name, List<Col> cols) {
        this.sheet = wb.createSheet(name);
        this.styles = styles;
        this.cols = cols;
        this.name = name;
        for (int i = 0; i < cols.size(); i++) {
            sheet.setColumnWidth(i, Math.min(255, cols.get(i).width()) * 256);
        }
        Row header = sheet.createRow(nextRow++);
        header.setHeightInPoints(32);
        for (int i = 0; i < cols.size(); i++) {
            Cell c = header.createCell(i);
            c.setCellValue(cols.get(i).header());
            c.setCellStyle(styles.header);
        }
        sheet.createFreezePane(0, 1);
    }

    String name() {
        return name;
    }

    long dataRows() {
        return dataRows;
    }

    boolean truncated() {
        return truncated;
    }

    /** Escribe una fila de datos; los valores pueden ser LocalDate, java.sql.Date, BigDecimal, Number, Boolean, String o null (celda vacía). */
    void row(Object... values) {
        if (dataRows >= MAX_DATA_ROWS) {
            truncated = true;
            return;
        }
        Row row = sheet.createRow(nextRow++);
        dataRows++;
        for (int i = 0; i < cols.size() && i < values.length; i++) {
            Object v = values[i];
            if (v == null) {
                continue;
            }
            Col col = cols.get(i);
            Cell cell = row.createCell(i);
            cell.setCellStyle(styles.of(col.type()));
            switch (col.type()) {
                case DATE -> {
                    LocalDate d = v instanceof java.sql.Date sd ? sd.toLocalDate() : (LocalDate) v;
                    cell.setCellValue(d);
                }
                case MONEY, PERCENT, INT -> cell.setCellValue(v instanceof BigDecimal b ? b.doubleValue() : ((Number) v).doubleValue());
                case ENUM -> cell.setCellValue(Labels.es(String.valueOf(v)));
                default -> cell.setCellValue(v instanceof Boolean b ? (b ? "Sí" : "No") : String.valueOf(v));
            }
        }
    }

    /** Cierra la hoja: filtro automático sobre el encabezado y los datos escritos. */
    void finish() {
        if (!cols.isEmpty()) {
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, nextRow - 1), 0, cols.size() - 1));
        }
    }

    SXSSFSheet raw() {
        return sheet;
    }
}
