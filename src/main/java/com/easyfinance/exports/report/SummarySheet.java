package com.easyfinance.exports.report;

import com.easyfinance.networth.application.response.NetWorthViews.NetWorthView;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Hoja «Resumen»: alcance, semántica temporal, totales oficiales y notas de lectura. Se crea primera y se llena al final (necesita los conteos). */
final class SummarySheet {

    private final SXSSFSheet sheet;
    private final SheetSink.Styles styles;
    private int row = 0;

    SummarySheet(SXSSFWorkbook wb, SheetSink.Styles styles) {
        this.sheet = wb.createSheet("Resumen");
        this.styles = styles;
        sheet.setColumnWidth(0, 58 * 256);
        sheet.setColumnWidth(1, 24 * 256);
        sheet.setColumnWidth(2, 16 * 256);
        sheet.setColumnWidth(3, 100 * 256);
    }

    private void title(String text) {
        Row r = sheet.createRow(row++);
        Cell c = r.createCell(0);
        c.setCellValue(text);
        c.setCellStyle(styles.title);
    }

    private void section(String text) {
        row++;
        Row r = sheet.createRow(row++);
        for (int i = 0; i < 4; i++) {
            r.createCell(i).setCellStyle(styles.header);
        }
        r.getCell(0).setCellValue(text);
        r.getCell(1).setCellValue("Valor");
        r.getCell(2).setCellValue("Fiabilidad");
        r.getCell(3).setCellValue("Nota");
    }

    private void note(String text) {
        Row r = sheet.createRow(row++);
        Cell c = r.createCell(0);
        c.setCellValue(text);
    }

    /** Valor nulo con fiabilidad desconocida se muestra como texto «Desconocido», nunca como 0. */
    private void line(String label, Object value, String reliability, String noteText) {
        Row r = sheet.createRow(row++);
        r.createCell(0).setCellValue(label);
        Cell v = r.createCell(1);
        if (value == null) {
            if ("UNKNOWN".equals(reliability)) {
                v.setCellValue("Desconocido");
            }
        } else if (value instanceof BigDecimal b) {
            v.setCellValue(b.doubleValue());
            v.setCellStyle(styles.of(ColType.MONEY));
        } else if (value instanceof LocalDate d) {
            v.setCellValue(d);
            v.setCellStyle(styles.of(ColType.DATE));
        } else if (value instanceof Number n) {
            v.setCellValue(n.doubleValue());
            v.setCellStyle(styles.of(ColType.INT));
        } else {
            v.setCellValue(String.valueOf(value));
        }
        if (reliability != null) {
            r.createCell(2).setCellValue(Labels.es(reliability));
        }
        if (noteText != null) {
            r.createCell(3).setCellValue(noteText);
        }
    }

    void fill(ReportContext ctx, String accountName, FinancialReportService.Totals t, NetWorthView nw, FinancialReportService.CardTotals cards, Map<String, Long> counts, List<String> truncated, List<String> notes) {
        title("Easy Finance - Informe financiero general");
        note("Documento de SOLO CONSULTA: no es reimportable. No contiene credenciales ni datos técnicos sensibles.");
        section("Alcance");
        line("Cuenta", accountName, null, null);
        line("Generado (UTC)", Instant.now().toString(), null, null);
        line("Rango de movimientos", ctx.from() == null && ctx.to() == null ? "Todo el histórico" : (ctx.from() == null ? "Desde el inicio" : ctx.from()) + " a " + (ctx.to() == null ? "hoy" : ctx.to()), null,
                "Solo filtra los movimientos del período (ingresos, gastos, pagos, cobros, transferencias, cierres y aportes).");
        line("Fecha de corte de saldos", ctx.cutoff(), null, "Es la fecha «hasta» (o hoy si no se indicó, nunca posterior a hoy).");
        line("Moneda", "COP", null, null);

        section("Cobertura y límites");
        boolean toFuture = ctx.to() != null && ctx.to().isAfter(ctx.today());
        if (t.coverage().isEmpty() && truncated.isEmpty()) {
            note("Sin recortes: los totales del Resumen cubren el mismo rango que las hojas detalladas.");
        }
        t.coverage().forEach(this::note);
        truncated.forEach(n -> note("La hoja «" + n + "» se truncó al máximo de filas de Excel: sus totales son parciales."));
        note("Límites de los servicios oficiales: los flujos financieros solo llegan hasta hoy y admiten como máximo 10 años por consulta; los saldos y el patrimonio se calculan a la fecha de corte (nunca futura).");
        note("Proyectos: «Presupuesto vigente» es la suma de las líneas de presupuesto activas (no depende del rango) y lo ejecutado es acumulado hasta la fecha de corte; no se filtra por «desde».");
        note("Tarjetas: se usa la lectura del módulo Tarjetas; con una fecha de corte anterior a hoy la deuda usa el estado actual de las deudas (cifra parcial).");

        section("Semántica temporal");
        note("1) Movimientos del período: filtrados por «desde/hasta» sobre su fecha efectiva (ingresos: período financiero efectivo, con la fecha de recepción visible; gastos: fecha del gasto).");
        note("2) Saldos acumulados (cuentas financieras, fondos, deudas, cuentas por cobrar, activos, patrimonio): a la fecha de corte, con los cálculos oficiales del sistema.");
        note("3) Catálogos (categorías, medios de pago, participantes): completos, sin filtro de fechas.");
        note("4) Compromisos futuros (vencimientos de tarjetas, recurrencias, cuotas presupuestadas, fines de deuda, metas de fondos, compromisos de proyectos): desde la fecha de corte hacia adelante.");

        section("Movimientos del período (sin doble conteo)");
        line("Ingresos registrados (activos)", t.incomesRegistered(), "CONFIRMED", "RECIBIDO: por fecha de recepción (caja), sin importar el período financiero asignado. Incluye préstamos recibidos, recuperaciones de capital y ventas de activos registrados como ingreso; la hoja Ingresos los separa (columna «Suma en recibido»). Cancelados no suman (" + t.incomesCancelled() + ").");
        line("Ingresos asignados al período (analítica mensual)", t.incomesAssigned(), "CONFIRMED",
                "Por período financiero efectivo: un ingreso con período fijado manualmente cuenta en su período asignado y no en el de recepción; sin asignación cuenta por su fecha. Es la cifra del tablero mensual y la columna «Suma en asignado» de la hoja Ingresos, que además lista (marcados «No» en esa columna) los ingresos recibidos en el rango pero asignados a otro período.");
        String fr = t.flowsReliability();
        if (t.flows() != null) {
            var f = t.flows().total();
            String span = " Período efectivo de los flujos: " + t.flowsFromUsed() + " a " + t.flowsToUsed() + (t.flowsNote() == null ? "" : ". " + t.flowsNote());
            line("Ingresos operativos (oficial, flujos financieros)", f.income().operating(), fr, "No incluye préstamos recibidos, recuperación de capital prestado ni venta de activos." + span);
            line("Ingresos financieros (intereses cobrados)", f.income().financial(), fr, "Intereses de dinero prestado." + span);
            line("Consumo económico total (oficial)", f.consumption().total(), fr, "Gastos de consumo + costo financiero de deudas y tarjetas." + span);
            line("   de lo cual consumo no financiero", f.consumption().nonFinancial(), fr, null);
            line("   de lo cual costo financiero (intereses, comisiones)", f.consumption().financialCost().paid().add(f.consumption().financialCost().withheld()), fr, null);
            line("Resultado económico del período (oficial)", f.economicResult(), fr, "Ingresos - consumo monetario." + span);
        } else {
            line("Totales oficiales de flujos", null, "UNKNOWN", t.flowsNote());
        }
        line("Gastos registrados que suman (analítica de gastos)", t.expensesCounted(), "CONFIRMED", t.expensesCountedN() + " gastos activos. Excluye cancelados (" + t.expensesCancelled() + ") y gastos técnicos conciliados.");
        line("Gastos técnicos conciliados excluidos del total", t.expensesExcluded(), "CONFIRMED", t.expensesExcludedN() + " gastos generados por un pago de deuda ya conciliado con un gasto original: se listan pero no suman (evita doble conteo).");
        line("Pagos de deudas - capital", t.debtCapital(), "CONFIRMED", "Amortización: no es consumo.");
        line("Pagos de deudas - intereses", t.debtInterest(), "CONFIRMED", "Costo financiero.");
        line("Cobros de cuentas por cobrar - capital recuperado", t.collectionCapital(), "CONFIRMED", "Recuperación de capital: NO es ingreso económico.");
        line("Cobros de cuentas por cobrar - intereses cobrados", t.collectionInterest(), "CONFIRMED", "Ingreso financiero.");
        line("Transferencias entre cuentas propias", t.transfers(), "CONFIRMED", "Ni ingreso ni gasto. Los pagos de tarjeta NO son consumos.");
        line("Cierres de tarjeta pagados", t.cardSettlements(), "CONFIRMED", "Salida de caja que cancela deuda de tarjeta; no es consumo.");
        line("Aportes netos a fondos", t.fundNet(), "CONFIRMED", "Aportes menos retiros y usos del período (reserva, no es gasto).");

        section("Saldos a la fecha de corte");
        if (nw == null) {
            line("Patrimonio", null, "UNKNOWN", "No se pudo calcular a la fecha de corte.");
        } else {
            var c = nw.components();
            boolean complete = "COMPLETE".equals(nw.completeness()) && !toFuture;
            String rel = complete ? "CONFIRMED" : "PARTIAL";
            line("Liquidez", c.liquidity(), c.liquidity() == null ? "UNKNOWN" : rel, c.liquidity() == null ? "Sin saldos iniciales registrados: se desconoce, no es 0." : null);
            line("Cuentas por cobrar (capital)", c.receivablesPrincipal(), rel, null);
            line("Deudas (capital pendiente)", c.debtsPrincipal().total(), rel, null);
            line("Deuda de tarjetas", c.cardLiabilities(), rel, null);
            line("Activos no financieros (valoración declarada)", c.nonFinancialAssets(), "ESTIMATED", "Solo activos valorados; los demás se excluyen, nunca se valoran en 0.");
            line("Posición financiera neta", nw.financialNetPosition(), nw.financialNetPosition() == null ? "UNKNOWN" : rel, null);
            line("Patrimonio total", nw.totalNetWorth(), nw.totalNetWorth() == null ? "UNKNOWN" : rel, "Cifra oficial del módulo de patrimonio.");
        }

        line("Tarjetas activas (módulo Tarjetas)", cards.active(), null, "Incluye las tarjetas sin cuenta financiera vinculada. Las canceladas o inactivas no suman.");
        line("Deuda de tarjetas activas (módulo Tarjetas)", cards.debt(), cards.reliability(), "Misma cifra que el módulo Tarjetas (GET /cards/simple). Puede diferir de «Deuda de tarjetas» del patrimonio, que usa otra fuente.");
        line("Cupo aprobado de tarjetas activas", cards.limit(), cards.withoutLimit() > 0 ? "PARTIAL" : cards.reliability(), cards.note());
        line("Cupo disponible de tarjetas activas", cards.available(), cards.withoutLimit() > 0 ? "PARTIAL" : cards.reliability(), "Cupo aprobado - deuda, solo de tarjetas con cupo configurado.");

        section("Proyectos (acumulado, sin filtro por «desde»)");
        line("Proyectos - presupuesto vigente (líneas activas)", t.projectsBudget(), "CONFIRMED", "Suma de las líneas de presupuesto activas de todos los proyectos; no depende del rango.");
        line("Proyectos - ejecutado a la fecha de corte", t.projectsExecuted(), "CONFIRMED", "Gastos asignados a proyectos con fecha hasta el corte; acumulado, no solo del rango.");

        section("Hojas del informe (filas de datos)");
        counts.forEach((name, n) -> line(name, n, null, truncated.contains(name) ? "TRUNCADA: se alcanzó el máximo de filas de Excel." : null));

        section("Avisos de lectura");
        if (notes.isEmpty()) {
            note("Sin avisos.");
        }
        notes.forEach(this::note);
        note("«Fiabilidad»: Confirmado (cálculo completo), Estimado (depende de supuestos o datos antiguos), Parcial (faltan datos), Desconocido (no se puede calcular; nunca se muestra como 0).");
        note("Los registros CANCELADOS se listan con su estado pero no suman en ningún total.");
    }
}
