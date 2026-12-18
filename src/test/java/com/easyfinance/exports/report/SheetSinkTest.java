package com.easyfinance.exports.report;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SheetSinkTest {

    private static final List<Col> COLS = List.of(Col.text("Texto", 10), Col.date("Fecha"), Col.money("Monto"), Col.pct("Porcentaje"), Col.num("Cantidad"), Col.en("Estado"));

    @Test
    void stylesAreSharedAcrossThousandsOfRowsAndNullsAreBlankNotZero() throws Exception {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(5)) {
            SheetSink.Styles styles = new SheetSink.Styles(wb);
            int before = wb.getXSSFWorkbook().getStylesSource().getNumCellStyles();
            SheetSink sink = new SheetSink(wb, styles, "Prueba", COLS);
            for (int i = 0; i < 5000; i++) {
                sink.row("=1+1 fila " + i, LocalDate.of(2026, 1, 1).plusDays(i % 300), new BigDecimal("1234.50"), new BigDecimal("0.25"), 3, "ACTIVE");
            }
            sink.row(null, null, null, null, null, null);
            sink.finish();
            assertThat(wb.getXSSFWorkbook().getStylesSource().getNumCellStyles()).isEqualTo(before);
            var sheet = wb.getSheet("Prueba");
            assertThat(sink.dataRows()).isEqualTo(5001);
            assertThat(sheet.getPaneInformation()).isNotNull();
        }
    }

    @Test
    void typesAreRealDatesNumbersAndTranslatedStates() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (SXSSFWorkbook wb = new SXSSFWorkbook(5)) {
            SheetSink sink = new SheetSink(wb, new SheetSink.Styles(wb), "T", COLS);
            sink.row("=SUMA(A1)", LocalDate.of(2026, 11, 5), new BigDecimal("1234.50"), new BigDecimal("0.25"), 3, "CANCELLED");
            sink.row(null, null, null, null, null, "CODIGO_NUEVO");
            sink.finish();
            wb.write(out);
            wb.dispose();
        }
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(out.toByteArray()))) {
            var row = wb.getSheet("T").getRow(1);
            assertThat(row.getCell(0).getCellType()).isEqualTo(CellType.STRING); // nunca una fórmula
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("=SUMA(A1)");
            assertThat(row.getCell(1).getLocalDateTimeCellValue().toLocalDate()).isEqualTo(LocalDate.of(2026, 11, 5));
            assertThat(row.getCell(2).getNumericCellValue()).isEqualTo(1234.5);
            assertThat(row.getCell(2).getCellStyle().getDataFormatString()).contains("$").contains("#,##0.00");
            assertThat(row.getCell(3).getCellStyle().getDataFormatString()).isEqualTo("0.00%");
            assertThat(row.getCell(5).getStringCellValue()).isEqualTo("Cancelado");
            var blank = wb.getSheet("T").getRow(2);
            assertThat(blank.getCell(2)).isNull(); // vacío, no 0
            assertThat(blank.getCell(5).getStringCellValue()).isEqualTo("CODIGO_NUEVO");
        }
    }

    @Test
    void filenameCarriesTheRangeOnlyWhenOneIsGiven() {
        LocalDate today = LocalDate.of(2026, 12, 10);
        assertThat(FinancialReportService.filename(today, null, null)).isEqualTo("easy-finance-informe-financiero-2026-12-10.xlsx");
        assertThat(FinancialReportService.filename(today, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31)))
                .isEqualTo("easy-finance-informe-financiero-2026-12-10_2026-01-01_2026-03-31.xlsx");
        assertThat(FinancialReportService.filename(today, null, LocalDate.of(2026, 3, 31))).contains("_inicio_2026-03-31");
    }

    @Test
    void everySqlSheetDeclaresItsColumnsAndUsesOnlyScopedNamedParameters() {
        for (SqlSheet s : List.of(ReportSheets.INGRESOS, ReportSheets.GASTOS, ReportSheets.DEUDAS, ReportSheets.PAGOS_DEUDAS, ReportSheets.CUENTAS_POR_COBRAR, ReportSheets.COBROS, ReportSheets.FONDOS,
                ReportSheets.PROYECTOS, ReportSheets.COMPROMISOS, ReportSheets.CATEGORIAS, ReportSheets.MEDIOS_PAGO, ReportSheets.PARTICIPANTES)) {
            assertThat(s.sql()).as(s.name()).contains(":accountId");
            assertThat(s.sql().toLowerCase()).as(s.name()).doesNotContain("password").doesNotContain("refresh_tokens").doesNotContain("from users");
            assertThat(s.cols()).as(s.name()).isNotEmpty();
            assertThat(s.name().length()).as(s.name()).isLessThanOrEqualTo(31);
        }
    }
}
