package com.easyfinance.imports.infrastructure.excel;

import com.easyfinance.imports.application.port.out.ImportTemplateWriterPort;
import com.easyfinance.imports.application.template.ColumnSpec;
import com.easyfinance.imports.application.template.TemplateSpec;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Comment;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.Drawing;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Genera la plantilla: «Instrucciones», «Plantilla» (solo cabeceras; obligatorias en negrita/color con sufijo « *» y comentario), «Ejemplo» (filas de
 * muestra en hoja APARTE) y «Valores» (oculta) con los catálogos vigentes que alimentan las listas desplegables. Las listas se dimensionan al catálogo
 * real (sin límite artificial de filas) y se aplican a toda la columna.
 */
@Component
public class PoiImportTemplateWriter implements ImportTemplateWriterPort {

    static final String INSTRUCTIONS_SHEET = "Instrucciones";
    static final String EXAMPLE_SHEET = "Ejemplo";
    static final String VALUES_SHEET = "Valores";
    private static final int LAST_ROW = 1_048_575;

    @Override
    public byte[] write(TemplateSpec spec) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(workbook);
            Sheet instructions = workbook.createSheet(INSTRUCTIONS_SHEET);
            Sheet template = workbook.createSheet(PoiImportSheetReader.DATA_SHEET);
            Sheet example = workbook.createSheet(EXAMPLE_SHEET);
            Sheet values = workbook.createSheet(VALUES_SHEET);

            Map<String, int[]> catalogRanges = writeValues(values, spec);
            writeInstructions(instructions, spec, styles);
            writeTemplate(template, spec, styles, catalogRanges);
            writeExample(example, spec, styles);

            workbook.setSheetVisibility(workbook.getSheetIndex(values), SheetVisibility.HIDDEN);
            workbook.setActiveSheet(0);
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException("No se pudo generar la plantilla de importación.", ex);
        }
    }

    /** Escribe cada catálogo en su columna de «Valores» y devuelve {columna, filas} para construir las listas. */
    private Map<String, int[]> writeValues(Sheet sheet, TemplateSpec spec) {
        Map<String, List<String>> all = new LinkedHashMap<>(spec.catalogs());
        for (ColumnSpec column : spec.columns()) {
            if (column.catalog() == null && !column.inlineValues().isEmpty()) {
                all.put(column.header(), column.inlineValues());
            }
        }
        Map<String, int[]> ranges = new LinkedHashMap<>();
        int index = 0;
        int maxRows = 0;
        for (Map.Entry<String, List<String>> entry : all.entrySet()) {
            maxRows = Math.max(maxRows, entry.getValue().size());
        }
        for (int r = 0; r <= maxRows; r++) {
            sheet.createRow(r);
        }
        for (Map.Entry<String, List<String>> entry : all.entrySet()) {
            sheet.getRow(0).createCell(index).setCellValue(entry.getKey());
            List<String> items = entry.getValue();
            for (int r = 0; r < items.size(); r++) {
                sheet.getRow(r + 1).createCell(index).setCellValue(items.get(r));
            }
            ranges.put(entry.getKey(), new int[]{index, items.size()});
            sheet.setColumnWidth(index, 40 * 256);
            index++;
        }
        return ranges;
    }

    private void writeInstructions(Sheet sheet, TemplateSpec spec, Styles styles) {
        int rowIndex = 0;
        Cell title = sheet.createRow(rowIndex++).createCell(0);
        title.setCellValue(spec.title());
        title.setCellStyle(styles.title);
        rowIndex++;
        for (String line : spec.instructions()) {
            Cell cell = sheet.createRow(rowIndex++).createCell(0);
            cell.setCellValue(line);
            if (!line.isEmpty() && !line.startsWith("•") && !Character.isDigit(line.charAt(0)) && !line.endsWith(".")) {
                cell.setCellStyle(styles.section);
            }
        }
        rowIndex++;
        Row header = sheet.createRow(rowIndex++);
        String[] titles = {"Columna", "Obligatoria", "Formato", "Descripción", "Ejemplo"};
        for (int i = 0; i < titles.length; i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(titles[i]);
            cell.setCellStyle(styles.header);
        }
        for (ColumnSpec column : spec.columns()) {
            Row row = sheet.createRow(rowIndex++);
            row.createCell(0).setCellValue(column.header());
            Cell required = row.createCell(1);
            required.setCellValue(column.required() ? "Obligatoria" : "Opcional");
            if (column.required()) {
                required.setCellStyle(styles.requiredLabel);
            }
            row.createCell(2).setCellValue(kindLabel(column.kind()));
            row.createCell(3).setCellValue(column.description());
            row.createCell(4).setCellValue(column.example());
        }
        sheet.setColumnWidth(0, 28 * 256);
        sheet.setColumnWidth(1, 14 * 256);
        sheet.setColumnWidth(2, 22 * 256);
        sheet.setColumnWidth(3, 110 * 256);
        sheet.setColumnWidth(4, 28 * 256);
    }

    private static String kindLabel(ColumnSpec.Kind kind) {
        return switch (kind) {
            case TEXT -> "Texto";
            case DATE -> "Fecha (aaaa-mm-dd)";
            case AMOUNT -> "Importe (número > 0)";
            case INTEGER -> "Número entero";
            case PERCENT -> "Porcentaje";
        };
    }

    private void writeTemplate(Sheet sheet, TemplateSpec spec, Styles styles, Map<String, int[]> catalogRanges) {
        CreationHelper helper = sheet.getWorkbook().getCreationHelper();
        Drawing<?> drawing = sheet.createDrawingPatriarch();
        Row header = sheet.createRow(0);
        DataValidationHelper validations = sheet.getDataValidationHelper();
        for (int i = 0; i < spec.columns().size(); i++) {
            ColumnSpec column = spec.columns().get(i);
            Cell cell = header.createCell(i);
            cell.setCellValue(column.required() ? column.header() + " *" : column.header());
            cell.setCellStyle(column.required() ? styles.requiredHeader : styles.header);
            if (!column.description().isBlank()) {
                ClientAnchor anchor = helper.createClientAnchor();
                anchor.setCol1(i);
                anchor.setCol2(i + 3);
                anchor.setRow1(0);
                anchor.setRow2(5);
                Comment comment = drawing.createCellComment(anchor);
                comment.setString(helper.createRichTextString((column.required() ? "OBLIGATORIA. " : "Opcional. ") + column.description()));
                cell.setCellComment(comment);
            }
            sheet.setDefaultColumnStyle(i, styles.forKind(column.kind()));
            sheet.setColumnWidth(i, Math.max(16, column.header().length() + 6) * 256);
            addValidation(sheet, validations, column, i, catalogRanges);
        }
        header.setHeightInPoints(24);
        sheet.createFreezePane(0, 1);
    }

    private void addValidation(Sheet sheet, DataValidationHelper helper, ColumnSpec column, int columnIndex, Map<String, int[]> catalogRanges) {
        CellRangeAddressList region = new CellRangeAddressList(1, LAST_ROW, columnIndex, columnIndex);
        DataValidation validation = null;
        String catalogName = column.catalog() != null ? column.catalog() : (column.inlineValues().isEmpty() ? null : column.header());
        if (catalogName != null && catalogRanges.containsKey(catalogName)) {
            int[] range = catalogRanges.get(catalogName);
            String letter = org.apache.poi.ss.util.CellReference.convertNumToColString(range[0]);
            int lastRow = Math.max(range[1], 1) + 1;
            validation = helper.createValidation(helper.createFormulaListConstraint(VALUES_SHEET + "!$" + letter + "$2:$" + letter + "$" + lastRow), region);
            validation.setErrorStyle(DataValidation.ErrorStyle.STOP);
            validation.setShowErrorBox(range[1] > 0);
            validation.createErrorBox("Valor no válido", "Elija un valor de la lista (hoja «Valores» de esta cuenta).");
            validation.setSuppressDropDownArrow(true);
        } else if (column.kind() == ColumnSpec.Kind.DATE) {
            validation = helper.createValidation(helper.createDateConstraint(DataValidationConstraint.OperatorType.GREATER_OR_EQUAL, "DATE(2000,1,1)", null, "yyyy-mm-dd"), region);
            validation.setErrorStyle(DataValidation.ErrorStyle.WARNING);
            validation.setShowErrorBox(true);
            validation.createErrorBox("Fecha no válida", "Use una fecha con formato aaaa-mm-dd.");
        } else if (column.kind() == ColumnSpec.Kind.AMOUNT) {
            validation = helper.createValidation(helper.createDecimalConstraint(DataValidationConstraint.OperatorType.GREATER_THAN, "0", null), region);
            validation.setErrorStyle(DataValidation.ErrorStyle.STOP);
            validation.setShowErrorBox(true);
            validation.createErrorBox("Importe no válido", "Escriba un número mayor que 0, sin símbolo de moneda ni separador de miles.");
        } else if (column.kind() == ColumnSpec.Kind.INTEGER) {
            validation = helper.createValidation(helper.createIntegerConstraint(DataValidationConstraint.OperatorType.GREATER_OR_EQUAL, "0", null), region);
            validation.setErrorStyle(DataValidation.ErrorStyle.STOP);
            validation.setShowErrorBox(true);
            validation.createErrorBox("Número no válido", "Escriba un número entero.");
        }
        if (validation != null) {
            sheet.addValidationData(validation);
        }
    }

    private void writeExample(Sheet sheet, TemplateSpec spec, Styles styles) {
        Row header = sheet.createRow(0);
        for (int i = 0; i < spec.columns().size(); i++) {
            Cell cell = header.createCell(i);
            cell.setCellValue(spec.columns().get(i).header());
            cell.setCellStyle(styles.header);
            sheet.setColumnWidth(i, Math.max(16, spec.columns().get(i).header().length() + 6) * 256);
        }
        int rowIndex = 1;
        for (List<String> example : spec.exampleRows()) {
            Row row = sheet.createRow(rowIndex++);
            for (int i = 0; i < example.size() && i < spec.columns().size(); i++) {
                row.createCell(i).setCellValue(example.get(i));
            }
        }
        Cell note = sheet.createRow(rowIndex + 1).createCell(0);
        note.setCellValue("Estas filas son solo de EJEMPLO y no se importan. Escriba sus datos en la hoja «" + PoiImportSheetReader.DATA_SHEET + "».");
        note.setCellStyle(styles.section);
    }

    private static final class Styles {
        final CellStyle title;
        final CellStyle section;
        final CellStyle header;
        final CellStyle requiredHeader;
        final CellStyle requiredLabel;
        private final CellStyle text;
        private final CellStyle date;
        private final CellStyle amount;
        private final CellStyle integer;
        private final CellStyle percent;

        Styles(XSSFWorkbook wb) {
            Font bold = wb.createFont();
            bold.setBold(true);
            Font big = wb.createFont();
            big.setBold(true);
            big.setFontHeightInPoints((short) 14);
            Font white = wb.createFont();
            white.setBold(true);
            white.setColor(IndexedColors.WHITE.getIndex());
            title = wb.createCellStyle();
            title.setFont(big);
            section = wb.createCellStyle();
            section.setFont(bold);
            header = wb.createCellStyle();
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setBorderBottom(BorderStyle.THIN);
            requiredHeader = wb.createCellStyle();
            requiredHeader.setFont(white);
            requiredHeader.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            requiredHeader.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            requiredHeader.setBorderBottom(BorderStyle.THIN);
            requiredLabel = wb.createCellStyle();
            requiredLabel.setFont(bold);
            DataFormat format = wb.createDataFormat();
            text = wb.createCellStyle();
            text.setDataFormat(format.getFormat("@"));
            date = wb.createCellStyle();
            date.setDataFormat(format.getFormat("yyyy-mm-dd"));
            amount = wb.createCellStyle();
            amount.setDataFormat(format.getFormat("#,##0.00"));
            integer = wb.createCellStyle();
            integer.setDataFormat(format.getFormat("0"));
            percent = wb.createCellStyle();
            percent.setDataFormat(format.getFormat("0.00%"));
        }

        CellStyle forKind(ColumnSpec.Kind kind) {
            return switch (kind) {
                case TEXT -> text;
                case DATE -> date;
                case AMOUNT -> amount;
                case INTEGER -> integer;
                case PERCENT -> percent;
            };
        }
    }
}
