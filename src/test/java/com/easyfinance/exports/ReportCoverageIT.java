package com.easyfinance.exports;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Coherencia entre los totales del Resumen y las hojas detalladas, y transparencia de los límites de los servicios oficiales (flujos: solo hasta hoy y como máximo
 * 10 años; saldos al corte; proyectos acumulados). «Hoy» de las pruebas = 2026-12-10.
 */
class ReportCoverageIT extends ExportsITSupport {

    private static final LocalDate TODAY = LocalDate.parse("2026-12-10");

    private record World(long accountId, Actor admin, ReportDataSeeder seed) {
        String path(String query) {
            return "/api/v1/accounts/" + accountId + "/exports/financial-report" + query;
        }
    }

    /** Datos de noviembre + un ingreso de hace más de 10 años y registros con fecha futura. */
    private World world() {
        Actor admin = actor("admin");
        long a = account("Cuenta cobertura");
        join(a, admin, "ACCOUNT_ADMIN");
        ReportDataSeeder seed = new ReportDataSeeder(jdbc, a, admin.participantId()).seed();
        seed.income(400_000, "2012-03-01", "ACTIVE", null, null, "Ingreso antiguo (más de 10 años)");
        seed.income(250_000, "2027-01-15", "ACTIVE", null, null, "Ingreso futuro");
        seed.expense(30_000, "2027-01-20", "ACTIVE", "MANUAL", null, null, "Gasto futuro");
        return new World(a, admin, seed);
    }

    private XlsxBook book(World w, String query) throws Exception {
        MockHttpServletResponse r = get(w.path(query), w.admin().bearer());
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return new XlsxBook(r.getContentAsByteArray());
    }

    private static BigDecimal money(Object o) {
        return o == null ? null : ((BigDecimal) o).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String col, Predicate<Map<String, Object>> filter) {
        return rows.stream().filter(filter).map(x -> money(x.get(col))).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static Predicate<Map<String, Object>> active() {
        return r -> "Activo".equals(r.get("Estado"));
    }

    /** Totales de movimientos del Resumen = suma de las hojas detalladas (siempre, con cualquier rango). */
    private void assertMovementTotalsMatchSheets(XlsxBook b) {
        assertThat(money(b.summary("Ingresos registrados (activos)").get("valor"))).isEqualByComparingTo(sum(b.rows("Ingresos"), "Monto registrado", active()));
        assertThat(money(b.summary("Gastos registrados que suman (analítica de gastos)").get("valor")))
                .isEqualByComparingTo(sum(b.rows("Gastos"), "Monto registrado", r -> "Sí".equals(r.get("Suma en total de gastos"))));
        assertThat(money(b.summary("Gastos técnicos conciliados excluidos del total").get("valor")))
                .isEqualByComparingTo(sum(b.rows("Gastos"), "Monto registrado", r -> "Activo".equals(r.get("Estado")) && "No".equals(r.get("Suma en total de gastos"))));
        assertThat(money(b.summary("Pagos de deudas - capital").get("valor"))).isEqualByComparingTo(sum(b.rows("Pagos de deudas"), "Capital", r -> "Sí".equals(r.get("Suma en totales"))));
        assertThat(money(b.summary("Pagos de deudas - intereses").get("valor"))).isEqualByComparingTo(sum(b.rows("Pagos de deudas"), "Intereses", r -> "Sí".equals(r.get("Suma en totales"))));
        assertThat(money(b.summary("Cobros de cuentas por cobrar - capital recuperado").get("valor")))
                .isEqualByComparingTo(sum(b.rows("Cobros recibidos"), "Capital recuperado (no es ingreso)", active()));
        assertThat(money(b.summary("Transferencias entre cuentas propias").get("valor"))).isEqualByComparingTo(sum(b.rows("Transferencias"), "Monto", r -> "Sí".equals(r.get("Suma en totales"))));
        assertThat(money(b.summary("Cierres de tarjeta pagados").get("valor"))).isEqualByComparingTo(sum(b.rows("Cierres de tarjetas"), "Monto pagado", r -> "Sí".equals(r.get("Suma en totales"))));
        // proyectos: acumulado, igual a la hoja
        assertThat(money(b.summary("Proyectos - presupuesto vigente (líneas activas)").get("valor"))).isEqualByComparingTo(sum(b.rows("Proyectos"), "Presupuesto vigente", r -> true));
        assertThat(money(b.summary("Proyectos - ejecutado a la fecha de corte").get("valor"))).isEqualByComparingTo(sum(b.rows("Proyectos"), "Ejecutado a la fecha de corte", r -> true));
    }

    /** Totales oficiales de flujos = suma de las columnas oficiales de las hojas dentro de la ventana efectivamente consultada. */
    private void assertFlowsMatchSheetsWithin(XlsxBook b, LocalDate from, LocalDate to) {
        Predicate<Map<String, Object>> inIncomes = r -> {
            LocalDate d = (LocalDate) r.get("Fecha de recepción");
            return d != null && !d.isBefore(from) && !d.isAfter(to);
        };
        assertThat(money(b.summary("Ingresos operativos (oficial, flujos financieros)").get("valor"))).isEqualByComparingTo(sum(b.rows("Ingresos"), "Ingreso operativo (oficial)", inIncomes));
        Predicate<Map<String, Object>> inExpenses = r -> {
            LocalDate d = (LocalDate) r.get("Fecha del gasto");
            return d != null && !d.isBefore(from) && !d.isAfter(to);
        };
        Predicate<Map<String, Object>> inPayments = r -> {
            LocalDate d = (LocalDate) r.get("Fecha del pago");
            return d != null && !d.isBefore(from) && !d.isAfter(to);
        };
        BigDecimal consumption = sum(b.rows("Gastos"), "Consumo económico (oficial)", inExpenses).add(sum(b.rows("Pagos de deudas"), "Costo financiero (oficial)", inPayments));
        assertThat(money(b.summary("Consumo económico total (oficial)").get("valor"))).isEqualByComparingTo(consumption);
    }

    @Test
    void boundedRangeHasNoCutsAndEverythingMatches() throws Exception {
        World w = world();
        try (XlsxBook b = book(w, "?from=2026-11-01&to=2026-11-30")) {
            assertMovementTotalsMatchSheets(b);
            assertFlowsMatchSheetsWithin(b, LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"));
            assertThat(b.summary("Ingresos operativos (oficial, flujos financieros)").get("fiabilidad")).isEqualTo("Confirmado");
            assertThat(b.summary("Consumo económico total (oficial)").get("fiabilidad")).isEqualTo("Confirmado");
            assertThat(b.allText()).contains("Sin recortes").doesNotContain("admiten como máximo 10 años: se calcularon desde");
            // el registro de hace 10 años y los futuros quedan fuera del rango y de ambos lados
            assertThat(b.rows("Ingresos")).extracting(x -> x.get("Descripción")).doesNotContain("Ingreso antiguo (más de 10 años)", "Ingreso futuro");
        }
    }

    @Test
    void fullHistoryClipsTheOfficialFlowsToTenYearsAndSaysSo() throws Exception {
        World w = world();
        try (XlsxBook b = book(w, "")) {
            assertMovementTotalsMatchSheets(b);
            // las hojas listan TODO el histórico (incluido el ingreso de 2012 y el futuro); los flujos oficiales solo la ventana de 10 años hasta hoy
            assertThat(b.rows("Ingresos")).extracting(x -> x.get("Descripción")).contains("Ingreso antiguo (más de 10 años)", "Ingreso futuro");
            assertFlowsMatchSheetsWithin(b, TODAY.minusYears(10), TODAY);
            assertThat(b.summary("Ingresos operativos (oficial, flujos financieros)").get("fiabilidad")).isEqualTo("Parcial");
            assertThat(b.summary("Consumo económico total (oficial)").get("fiabilidad")).isEqualTo("Parcial");
            assertThat(b.summary("Resultado económico del período (oficial)").get("fiabilidad")).isEqualTo("Parcial");
            String note = (String) b.summary("Ingresos operativos (oficial, flujos financieros)").get("nota");
            assertThat(note).contains(TODAY.minusYears(10).toString()).contains("10 años").contains(TODAY.toString());
            String text = b.allText();
            assertThat(text).contains("admiten como máximo 10 años: se calcularon desde " + TODAY.minusYears(10)).contains("Sin «hasta»").contains("posterior a hoy");
            assertThat(text).contains("Cobertura y límites");
        }
    }

    @Test
    void futureToIsClippedToTodayForBalancesAndFlowsAndFlaggedPartial() throws Exception {
        World w = world();
        try (XlsxBook b = book(w, "?from=2026-11-01&to=2027-03-31")) {
            assertMovementTotalsMatchSheets(b);
            // las hojas incluyen los registros de enero de 2027; los flujos oficiales solo hasta hoy
            assertThat(b.rows("Ingresos")).extracting(x -> x.get("Descripción")).contains("Ingreso futuro");
            assertFlowsMatchSheetsWithin(b, LocalDate.parse("2026-11-01"), TODAY);
            assertThat(b.summary("Ingresos operativos (oficial, flujos financieros)").get("fiabilidad")).isEqualTo("Parcial");
            assertThat(b.summary("Consumo económico total (oficial)").get("fiabilidad")).isEqualTo("Parcial");
            assertThat((String) b.summary("Consumo económico total (oficial)").get("nota")).contains("hasta hoy (" + TODAY + ")");
            // el corte de saldos es hoy y los saldos quedan marcados como parciales
            assertThat(b.summary("Fecha de corte de saldos").get("valor")).isEqualTo(TODAY);
            assertThat(b.summary("Patrimonio total").get("fiabilidad")).isEqualTo("Parcial");
            assertThat(b.rows("Patrimonio")).filteredOn(x -> "Patrimonio total".equals(x.get("Componente"))).allSatisfy(x -> assertThat(x.get("Fiabilidad")).isEqualTo("Parcial"));
            assertThat(b.allText()).contains("«Hasta» (2027-03-31) es posterior a hoy (2026-12-10)");
        }
    }

    @Test
    void rangeEntirelyInTheFutureReportsUnknownFlowsInsteadOfZero() throws Exception {
        World w = world();
        try (XlsxBook b = book(w, "?from=2027-01-01&to=2027-03-31")) {
            assertMovementTotalsMatchSheets(b);
            assertThat(money(b.summary("Ingresos registrados (activos)").get("valor"))).isEqualByComparingTo("250000");
            Map<String, Object> flows = b.summary("Totales oficiales de flujos");
            assertThat(flows.get("valor")).isEqualTo("Desconocido");
            assertThat(flows.get("fiabilidad")).isEqualTo("Desconocido");
            assertThat((String) flows.get("nota")).contains("después de hoy");
        }
    }
}
