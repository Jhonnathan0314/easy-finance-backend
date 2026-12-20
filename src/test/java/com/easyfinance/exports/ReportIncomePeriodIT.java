package com.easyfinance.exports;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Informe financiero: los ingresos se agrupan por su período financiero EFECTIVO (ciclo 15 -> 14). El total «Ingresos asignados al período» y la hoja
 * Ingresos usan la misma regla de pertenencia: un ingreso automático pertenece al informe si su fecha de recepción cae en [desde, hasta]; uno asignado
 * manualmente, si la ventana de inicio de su período asignado cae en [desde, hasta] (la regla de la analítica ASSIGNED). Las cifras por fecha real se rotulan «recibido».
 */
class ReportIncomePeriodIT extends ExportsITSupport {

    private long accountId;
    private Actor admin;
    private long category;

    private void world() {
        admin = actor("admin");
        accountId = account("Cuenta ciclos");
        join(accountId, admin, "ACCOUNT_ADMIN");
        category = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, 'Nomina', ?, 'INCOME', 'ACTIVE') RETURNING id", Long.class, accountId, "nomina" + System.nanoTime());
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?, 15, 2020, 1)", accountId);
    }

    private void income(String description, String amount, String date, Integer year, Integer month, String status) {
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status, assigned_period_year, assigned_period_month) VALUES (?,?,?,?,?, 'COP', ?::date, ?, ?, ?)",
                accountId, category, admin.participantId(), description, new BigDecimal(amount), date, status, year, month);
    }

    private void seed() {
        income("A auto 14/11 (nov)", "1000", "2026-11-14", null, null, "ACTIVE");
        income("B auto 15/11 (dic)", "2000", "2026-11-15", null, null, "ACTIVE");
        income("C auto 14/12 (dic)", "4000", "2026-12-14", null, null, "ACTIVE");
        income("D auto 15/12 (ene)", "8000", "2026-12-15", null, null, "ACTIVE");
        income("E explicito nov (fecha 20/11)", "16000", "2026-11-20", 2026, 11, "ACTIVE");
        income("F explicito ene (fecha 10/12)", "32000", "2026-12-10", 2027, 1, "ACTIVE");
        income("G explicito dic (fecha 20/12)", "64000", "2026-12-20", 2026, 12, "ACTIVE");
        income("H explicito nov (fecha 05/12)", "128000", "2026-12-05", 2026, 11, "ACTIVE");
        income("I cancelado auto 20/11", "256000", "2026-11-20", null, null, "CANCELLED");
        income("J explicito dic (fecha 20/01/2027)", "512000", "2027-01-20", 2026, 12, "ACTIVE");
        income("K auto 20/12 (ene)", "1024000", "2026-12-20", null, null, "ACTIVE");
    }

    private XlsxBook report(String from, String to) throws Exception {
        MockHttpServletResponse r = get("/api/v1/accounts/" + accountId + "/exports/financial-report?from=" + from + "&to=" + to, admin.bearer());
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return new XlsxBook(r.getContentAsByteArray());
    }

    private static BigDecimal money(Object o) {
        return ((BigDecimal) o).setScale(2);
    }

    private static List<String> descriptions(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> ((String) r.get("Descripción")).substring(0, 1)).sorted().collect(Collectors.toList());
    }

    private static final String ASG = "Suma en asignado (período financiero)";
    private static final String RCV = "Suma en recibido (fecha real)";

    private static BigDecimal summed(List<Map<String, Object>> rows) {
        return summed(rows, ASG);
    }

    private static BigDecimal summed(List<Map<String, Object>> rows, String column) {
        return rows.stream().filter(r -> "Sí".equals(r.get(column))).map(r -> money(r.get("Monto registrado"))).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    /** Los ingresos que pertenecen al período efectivo (columna asignado = Sí). */
    private static List<String> members(List<Map<String, Object>> rows) {
        return descriptions(rows.stream().filter(r -> "Sí".equals(r.get(ASG))).toList());
    }

    @Test
    void decemberPeriodReportHasNoForeignIncomesAndSheetMatchesTotals() throws Exception {
        world();
        seed();
        try (XlsxBook b = report("2026-11-15", "2026-12-14")) {
            var rows = b.rows("Ingresos");
            // pertenecen al periodo B, C (automaticos), G y J (asignados a dic; J se recibio en enero). Las etiquetas de nov (E, H) y de ene (F) NO suman
            // (H1: antes se colaban por su mes calendario). Los recibidos en el rango pero ajenos (E, F, H) y el cancelado (I) se listan, marcados «No» en asignado.
            assertThat(members(rows)).containsExactly("B", "C", "G", "J");
            assertThat(descriptions(rows)).containsExactly("B", "C", "E", "F", "G", "H", "I", "J");
            assertThat(summed(rows)).isEqualByComparingTo("582000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("582000");
            // lo RECIBIDO (caja) sigue por fecha real y la columna «recibido» lo reproduce
            assertThat(summed(rows, RCV)).isEqualByComparingTo("182000");
            assertThat(money(b.summary("Ingresos registrados (activos)").get("valor"))).isEqualByComparingTo("182000");
            // H2: columna de período efectivo (no el mes calendario de recepción) y fecha de recepción aparte
            Map<String, Object> g = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("G")).findFirst().orElseThrow();
            assertThat(g.get("Período financiero efectivo")).isEqualTo("2026-12");
            assertThat(g.get("Período fijado manualmente")).isEqualTo("Sí");
            assertThat(g.get("Fecha de recepción")).isEqualTo(LocalDate.of(2026, 12, 20));
            Map<String, Object> j = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("J")).findFirst().orElseThrow();
            assertThat(j.get("Período financiero efectivo")).isEqualTo("2026-12");
            assertThat(j.get("Fecha de recepción")).isEqualTo(LocalDate.of(2027, 1, 20));
            Map<String, Object> bRow = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("B")).findFirst().orElseThrow();
            assertThat(bRow.get("Período financiero efectivo")).isEqualTo("2026-12");
            assertThat(bRow.get("Período fijado manualmente")).isEqualTo("No");
        }
    }

    @Test
    void januaryPeriodReportAndAutomaticLabelsFollowTheCycleNotTheCalendarMonth() throws Exception {
        world();
        seed();
        try (XlsxBook b = report("2026-12-15", "2027-01-14")) {
            var rows = b.rows("Ingresos");
            // D (15/12) y K (20/12) son automaticos de enero 2027; F esta asignado a enero (inicio 15/12); G se recibio el 20/12 pero es de diciembre
            assertThat(members(rows)).containsExactly("D", "F", "K");
            assertThat(descriptions(rows)).containsExactly("D", "F", "G", "K");
            assertThat(rows.stream().filter(r -> "Sí".equals(r.get(ASG))).map(r -> r.get("Período financiero efectivo")).distinct().toList()).containsExactly("2027-01");
            assertThat(summed(rows)).isEqualByComparingTo("1064000");
            assertThat(summed(rows, RCV)).isEqualByComparingTo("1096000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("1064000");
        }
        // un informe de todo el historial: cada ingreso aparece exactamente una vez y la suma coincide con la tabla
        try (XlsxBook b = report("2026-01-01", "2027-12-31")) {
            var rows = b.rows("Ingresos");
            assertThat(rows).hasSize(11);
            assertThat(summed(rows)).isEqualByComparingTo(jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ? AND status = 'ACTIVE'", BigDecimal.class, accountId));
        }
    }

    @Test
    void reassigningAnIncomeMovesItBetweenReportsWithoutTouchingDateAmountOrAccount() throws Exception {
        world();
        seed();
        String before = jdbc.queryForObject("SELECT income_date || '|' || amount || '|' || COALESCE(financial_account_id::text, '') FROM incomes WHERE account_id = ? AND description LIKE 'C %'", String.class, accountId);
        jdbc.update("UPDATE incomes SET assigned_period_year = 2027, assigned_period_month = 1 WHERE account_id = ? AND description LIKE 'C %'", accountId);
        try (XlsxBook dec = report("2026-11-15", "2026-12-14"); XlsxBook jan = report("2026-12-15", "2027-01-14")) {
            assertThat(members(dec.rows("Ingresos"))).containsExactly("B", "G", "J");
            // C se asigno a enero: la ventana de su periodo (15/12) cae en el informe de enero, no en el de diciembre, y aparece una sola vez
            assertThat(members(jan.rows("Ingresos"))).containsExactly("C", "D", "F", "K");
        }
        assertThat(before).isEqualTo(jdbc.queryForObject("SELECT income_date || '|' || amount || '|' || COALESCE(financial_account_id::text, '') FROM incomes WHERE account_id = ? AND description LIKE 'C %'", String.class, accountId));
    }

    @Test
    void partialRangesUseTheWindowStartForAutomaticAndManualAlike() throws Exception {
        world();
        seed();
        // 20/12-31/12: ningun ingreso de Ene 2027 (ventana desde 15/12) pertenece, sea automatico (D, K) o manual (F)
        try (XlsxBook b = report("2026-12-20", "2026-12-31")) {
            var rows = b.rows("Ingresos");
            assertThat(members(rows)).isEmpty();
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("0");
            // lo recibido en el rango (G, K) se lista y se rotula como recibido, sin sumar en asignado
            assertThat(descriptions(rows)).containsExactly("G", "K");
            assertThat(summed(rows, RCV)).isEqualByComparingTo("1088000");
        }
        // un rango que contiene el 15/12 toma todos los de Ene 2027
        try (XlsxBook b = report("2026-12-15", "2026-12-15")) {
            assertThat(members(b.rows("Ingresos"))).containsExactly("D", "F", "K");
            assertThat(summed(b.rows("Ingresos"))).isEqualByComparingTo("1064000");
        }
    }

    @Test
    void reportTotalsSheetAndAnalyticsAgreeForTheSamePeriod() throws Exception {
        world();
        seed();
        String base = "/api/v1/accounts/" + accountId + "/analytics";
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var monthly = json.readTree(get(base + "/monthly-summary?year=2026&month=12&periodType=FINANCIAL_CYCLE", admin.bearer()).getContentAsString());
        var cat = json.readTree(get(base + "/incomes-by-category?from=2026-11-15&to=2026-12-14&incomeBasis=ASSIGNED&status=ACTIVE", admin.bearer()).getContentAsString());
        BigDecimal fromCategories = BigDecimal.ZERO;
        for (var item : cat.get("items")) fromCategories = fromCategories.add(new BigDecimal(item.get("amount").asText()));
        try (XlsxBook b = report("2026-11-15", "2026-12-14")) {
            BigDecimal total = money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"));
            assertThat(total).isEqualByComparingTo("582000");
            assertThat(summed(b.rows("Ingresos"))).isEqualByComparingTo(total);
            assertThat(new BigDecimal(monthly.get("assignedIncome").asText())).isEqualByComparingTo(total);
            assertThat(fromCategories).isEqualByComparingTo(total);
            assertThat(new BigDecimal(cat.get("incomeBridge").get("assigned").asText())).isEqualByComparingTo(total);
        }
    }
}
