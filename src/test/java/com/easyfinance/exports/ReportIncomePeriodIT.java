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
 * Informe financiero: los ingresos se agrupan por su período financiero EFECTIVO: el explícito o, si es automático, el mes de recepción + 1 (IncomePeriodRule).
 * Un ingreso pertenece al informe si el INICIO de la ventana (ciclo 15 -> 14) de la ETIQUETA de su período efectivo cae en [desde, hasta]. Las cifras por fecha real se rotulan «recibido».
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
        income("A auto 14/11 (dic)", "1000", "2026-11-14", null, null, "ACTIVE");
        income("B auto 15/11 (dic)", "2000", "2026-11-15", null, null, "ACTIVE");
        income("C auto 14/12 (ene)", "4000", "2026-12-14", null, null, "ACTIVE");
        income("D auto 15/12 (ene)", "8000", "2026-12-15", null, null, "ACTIVE");
        income("E explicito nov (fecha 20/11)", "16000", "2026-11-20", 2026, 11, "ACTIVE");
        income("F explicito ene (fecha 10/12)", "32000", "2026-12-10", 2027, 1, "ACTIVE");
        income("G explicito dic (fecha 20/12)", "64000", "2026-12-20", 2026, 12, "ACTIVE");
        income("H explicito nov (fecha 05/12)", "128000", "2026-12-05", 2026, 11, "ACTIVE");
        income("I cancelado auto 20/11 (dic)", "256000", "2026-11-20", null, null, "CANCELLED");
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
            // label Dec (window from 15/11): automatic A (14/11), B (15/11); manual G, J (J received in January). Nov (E, H) and Jan (C, D, F, K) labels are foreign.
            assertThat(members(rows)).containsExactly("A", "B", "G", "J");
            // received in the range and foreign (C, E, F, H) or cancelled (I) are listed, marked «No» in assigned
            assertThat(descriptions(rows)).containsExactly("A", "B", "C", "E", "F", "G", "H", "I", "J");
            assertThat(summed(rows)).isEqualByComparingTo("579000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("579000");
            assertThat(summed(rows, RCV)).isEqualByComparingTo("182000");
            assertThat(money(b.summary("Ingresos registrados (activos)").get("valor"))).isEqualByComparingTo("182000");
            Map<String, Object> a = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("A")).findFirst().orElseThrow();
            assertThat(a.get("Período financiero efectivo")).as("14/11 -> reception month + 1").isEqualTo("2026-12");
            assertThat(a.get("Período fijado manualmente")).isEqualTo("No");
            assertThat(a.get("Fecha de recepción")).isEqualTo(LocalDate.of(2026, 11, 14));
            Map<String, Object> g = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("G")).findFirst().orElseThrow();
            assertThat(g.get("Período financiero efectivo")).isEqualTo("2026-12");
            assertThat(g.get("Período fijado manualmente")).isEqualTo("Sí");
            Map<String, Object> j = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("J")).findFirst().orElseThrow();
            assertThat(j.get("Fecha de recepción")).isEqualTo(LocalDate.of(2027, 1, 20));
            Map<String, Object> c = rows.stream().filter(r -> ((String) r.get("Descripción")).startsWith("C")).findFirst().orElseThrow();
            assertThat(c.get("Período financiero efectivo")).as("14/12 -> January").isEqualTo("2027-01");
        }
    }

    @Test
    void januaryPeriodReportAndAllRangesFollowTheLabelWindowStart() throws Exception {
        world();
        seed();
        try (XlsxBook b = report("2026-12-15", "2027-01-14")) {
            var rows = b.rows("Ingresos");
            assertThat(members(rows)).containsExactly("C", "D", "F", "K");
            assertThat(descriptions(rows)).containsExactly("C", "D", "F", "G", "K");
            assertThat(rows.stream().filter(r -> "Sí".equals(r.get(ASG))).map(r -> r.get("Período financiero efectivo")).distinct().toList()).containsExactly("2027-01");
            assertThat(summed(rows)).isEqualByComparingTo("1068000");
            assertThat(summed(rows, RCV)).isEqualByComparingTo("1096000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("1068000");
        }
        try (XlsxBook b = report("2026-01-01", "2027-12-31")) {
            var rows = b.rows("Ingresos");
            assertThat(rows).hasSize(11);
            assertThat(summed(rows)).isEqualByComparingTo(jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ? AND status = 'ACTIVE'", BigDecimal.class, accountId));
            assertThat(summed(rows, RCV)).isEqualByComparingTo(summed(rows));
        }
    }

    @Test
    void reassigningAnIncomeMovesItBetweenReportsWithoutTouchingDateAmountOrAccount() throws Exception {
        world();
        seed();
        String before = jdbc.queryForObject("SELECT income_date || '|' || amount || '|' || COALESCE(financial_account_id::text, '') FROM incomes WHERE account_id = ? AND description LIKE 'B %'", String.class, accountId);
        jdbc.update("UPDATE incomes SET assigned_period_year = 2027, assigned_period_month = 1 WHERE account_id = ? AND description LIKE 'B %'", accountId);
        try (XlsxBook dec = report("2026-11-15", "2026-12-14"); XlsxBook jan = report("2026-12-15", "2027-01-14")) {
            assertThat(members(dec.rows("Ingresos"))).containsExactly("A", "G", "J");
            assertThat(members(jan.rows("Ingresos"))).containsExactly("B", "C", "D", "F", "K");
        }
        assertThat(before).isEqualTo(jdbc.queryForObject("SELECT income_date || '|' || amount || '|' || COALESCE(financial_account_id::text, '') FROM incomes WHERE account_id = ? AND description LIKE 'B %'", String.class, accountId));
    }

    @Test
    void partialRangesUseTheWindowStartOfTheLabelForAutomaticAndManualAlike() throws Exception {
        world();
        seed();
        // 20/12-31/12 holds no window start: no income belongs (neither automatic D, K, C nor manual F); received ones are listed as «recibido»
        try (XlsxBook b = report("2026-12-20", "2026-12-31")) {
            var rows = b.rows("Ingresos");
            assertThat(members(rows)).isEmpty();
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("0");
            assertThat(descriptions(rows)).containsExactly("G", "K");
            assertThat(summed(rows, RCV)).isEqualByComparingTo("1088000");
        }
        // a range holding 15/12 takes the whole January label
        try (XlsxBook b = report("2026-12-15", "2026-12-15")) {
            assertThat(members(b.rows("Ingresos"))).containsExactly("C", "D", "F", "K");
            assertThat(summed(b.rows("Ingresos"))).isEqualByComparingTo("1068000");
        }
    }

    @Test
    void octoberIncomesAreAllNovemberInTheReportTotalsAndSheet() throws Exception {
        world();
        int n = 0;
        for (String day : new String[]{"01", "10", "14", "15", "20", "31"}) {
            income("O" + (++n) + " octubre " + day, "1000", "2026-10-" + day, null, null, "ACTIVE");
        }
        income("P septiembre 30", "7", "2026-09-30", null, null, "ACTIVE");
        income("Q noviembre 01", "9", "2026-11-01", null, null, "ACTIVE");
        try (XlsxBook b = report("2026-10-15", "2026-11-14")) {
            var rows = b.rows("Ingresos");
            assertThat(members(rows)).containsExactly("O", "O", "O", "O", "O", "O");
            assertThat(rows.stream().filter(r -> "Sí".equals(r.get(ASG))).map(r -> r.get("Período financiero efectivo")).distinct().toList()).containsExactly("2026-11");
            assertThat(summed(rows)).isEqualByComparingTo("6000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("6000");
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
        var cashflow = json.readTree(get(base + "/cashflow-summary?from=2026-11-15&to=2026-12-14", admin.bearer()).getContentAsString());
        BigDecimal fromCategories = BigDecimal.ZERO;
        for (var item : cat.get("items")) fromCategories = fromCategories.add(new BigDecimal(item.get("amount").asText()));
        try (XlsxBook b = report("2026-11-15", "2026-12-14")) {
            BigDecimal total = money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"));
            assertThat(total).isEqualByComparingTo("579000");
            assertThat(summed(b.rows("Ingresos"))).isEqualByComparingTo(total);
            assertThat(new BigDecimal(monthly.get("assignedIncome").asText())).isEqualByComparingTo(total);
            assertThat(fromCategories).isEqualByComparingTo(total);
            assertThat(new BigDecimal(cashflow.get("assignedIncome").asText())).isEqualByComparingTo(total);
            assertThat(new BigDecimal(cashflow.get("totalIncome").asText())).as("default basis = ASSIGNED").isEqualByComparingTo(total);
            assertThat(new BigDecimal(cat.get("incomeBridge").get("assigned").asText())).isEqualByComparingTo(total);
        }
    }

    @Test
    void reportBeforeTheOpeningOfAFinancialAccountAnswers200WithCorrectIncomeFigures() throws Exception {
        world();
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts (account_id,name,normalized_name,kind,owner_participant_id,status) VALUES (?,?,?,?,?,'ACTIVE') RETURNING id",
                Long.class, accountId, "Cuenta posterior", "cuenta-posterior-" + System.nanoTime(), "BANK_ACCOUNT", admin.participantId());
        jdbc.update("INSERT INTO financial_account_opening_balances (account_id,financial_account_id,balance_date,amount,idempotency_key,request_hash,created_by) VALUES (?,?,?,?,?,?,?)",
                accountId, fa, LocalDate.of(2026, 12, 16), new BigDecimal("1000"), "open-" + System.nanoTime(), "a".repeat(64), admin.userId());
        for (String day : new String[]{"01", "15", "31"}) {
            income("O octubre " + day, "1000", "2026-10-" + day, null, null, "ACTIVE");
        }
        try (XlsxBook b = report("2026-10-15", "2026-11-14")) {
            assertThat(summed(b.rows("Ingresos"))).isEqualByComparingTo("3000");
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo("3000");
            var row = b.rows("Cuentas financieras").stream().filter(r -> "Cuenta posterior".equals(r.get("Cuenta financiera"))).findFirst().orElseThrow();
            assertThat(row.get("Saldo a la fecha de corte (tarjetas: deuda)")).isNull();
        }
    }
}
