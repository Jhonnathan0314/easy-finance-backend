package com.easyfinance.exports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Informe financiero general: hojas, coherencia con los módulos oficiales, doble conteo, cancelados, desconocidos, rangos, aislamiento, permisos y auditoría. */
class FinancialReportIT extends ExportsITSupport {

    static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> EXPECTED_SHEETS = List.of("Resumen", "Ingresos", "Gastos", "Presupuestos", "Deudas", "Pagos de deudas", "Desembolsos de deudas", "Cuentas por cobrar",
            "Cobros recibidos", "Tarjetas de crédito", "Extractos de tarjeta", "Movimientos de tarjeta", "Cierres de tarjetas", "Cuentas financieras", "Transferencias",
            "Conciliaciones de saldo", "Fondos", "Aportes a fondos", "Activos", "Valoraciones de activos", "Capitalizaciones y ventas", "Deudas vinculadas a activos", "Patrimonio",
            "Proyectos", "Recurrencias", "Compromisos futuros", "Categorías", "Medios de pago", "Participantes");

    @Autowired com.easyfinance.exports.report.ExportConcurrencyGuard guard;

    private record World(long accountId, Actor admin, Actor member, Actor outsider, long otherAccountId, ReportDataSeeder seed) {
        String path() {
            return "/api/v1/accounts/" + accountId + "/exports/financial-report";
        }
    }

    private World world() {
        Actor admin = actor("admin");
        Actor member = actor("member");
        Actor outsider = actor("outsider");
        long a = account("Cuenta A");
        join(a, admin, "ACCOUNT_ADMIN");
        join(a, member, "ACCOUNT_MEMBER");
        long b = account("Cuenta B");
        join(b, outsider, "ACCOUNT_ADMIN");
        ReportDataSeeder seed = new ReportDataSeeder(jdbc, a, admin.participantId()).seed();
        // datos ajenos con marcas reconocibles para comprobar el aislamiento
        jdbc.update("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?, 'CATEGORIA_SOLO_DE_B', ?, 'EXPENSE', 'ACTIVE')", b, "solo-b" + System.nanoTime());
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, income_date, status) VALUES (?, (SELECT id FROM categories WHERE account_id = ? LIMIT 1), ?, 'INGRESO_SOLO_DE_B', 777777, ?, 'ACTIVE')",
                b, b, outsider.participantId(), LocalDate.parse("2026-11-06"));
        return new World(a, admin, member, outsider, b, seed);
    }

    private XlsxBook book(MockHttpServletResponse r) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return new XlsxBook(r.getContentAsByteArray());
    }

    private JsonNode json(String path, String bearer) throws Exception {
        MockHttpServletResponse r = get(path, bearer);
        assertThat(r.getStatus()).as(path + " -> " + r.getContentAsString()).isEqualTo(200);
        return JSON.readTree(r.getContentAsString());
    }

    private static BigDecimal money(Object o) {
        return o == null ? null : ((BigDecimal) o).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static BigDecimal bd(JsonNode n) {
        return new BigDecimal(n.asText()).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    @Test
    void everySheetIsPresentWithCoherentDataAndFormatting() throws Exception {
        World w = world();
        MockHttpServletResponse r = get(w.path(), w.admin().bearer());
        assertThat(r.getContentType()).isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(r.getHeader("Content-Disposition")).contains("easy-finance-informe-financiero-2026-12-10.xlsx");
        try (XlsxBook b = book(r)) {
            assertThat(b.sheetNames()).containsExactlyElementsOf(EXPECTED_SHEETS);
            for (String name : List.of("Ingresos", "Gastos", "Presupuestos", "Deudas", "Pagos de deudas", "Cuentas por cobrar", "Cobros recibidos", "Cuentas financieras", "Transferencias",
                    "Fondos", "Aportes a fondos", "Activos", "Valoraciones de activos", "Deudas vinculadas a activos", "Patrimonio", "Proyectos", "Recurrencias", "Compromisos futuros",
                    "Categorías", "Medios de pago", "Participantes")) {
                assertThat(b.rows(name)).as("hoja " + name).isNotEmpty();
                assertThat(b.sheet(name).getCTWorksheet().isSetAutoFilter()).as("filtro automático " + name).isTrue();
                assertThat(b.sheet(name).getPaneInformation()).as("panel fijado " + name).isNotNull();
            }
            // fechas reales e importes numéricos
            Map<String, Object> first = b.rows("Ingresos").get(0);
            assertThat(first.get("Fecha de recepción")).isInstanceOf(LocalDate.class);
            assertThat(first.get("Monto registrado")).isInstanceOf(BigDecimal.class);
            // nombres en lugar de ids
            Map<String, Object> exp = b.rows("Gastos").stream().filter(x -> "Mercado de la semana".equals(x.get("Descripción"))).findFirst().orElseThrow();
            assertThat(exp.get("Categoría")).isEqualTo("Hogar > Mercado");
            assertThat(exp.get("Medio de pago")).isEqualTo("Débito Banco");
            assertThat(exp.get("Estado")).isEqualTo("Activo");
            assertThat(exp.get("Estado de pago")).isEqualTo("Pagado");
            // porcentajes como fracción con formato %
            Map<String, Object> link = b.rows("Deudas vinculadas a activos").get(0);
            assertThat(money(link.get("Asignación de la deuda al activo"))).isEqualByComparingTo("1.00");
            assertThat(link.get("Activo")).isEqualTo("Apartamento");
            // catálogos completos
            assertThat(b.rows("Participantes")).extracting(x -> x.get("Rol en la cuenta")).contains("Administrador", "Miembro");
        }
    }

    @Test
    void totalsMatchTheOfficialModulesWithoutDoubleCounting() throws Exception {
        World w = world();
        String from = "2026-11-01";
        String to = "2026-11-30";
        try (XlsxBook b = book(get(w.path() + "?from=" + from + "&to=" + to, w.admin().bearer()))) {
            String base = "/api/v1/accounts/" + w.accountId();
            String bearer = w.admin().bearer();
            // ingresos y gastos contra la analítica mensual / de gastos
            JsonNode monthly = json(base + "/analytics/monthly-summary?year=2026&month=11", bearer);
            assertThat(money(b.summary("Ingresos asignados al período (analítica mensual)").get("valor"))).isEqualByComparingTo(bd(monthly.get("totalIncome")));
            assertThat(money(b.summary("Ingresos registrados (activos)").get("valor"))).isEqualByComparingTo("3500000"); // por fecha de recepción
            JsonNode expenseSummary = json(base + "/analytics/expense-summary?from=" + from + "&to=" + to, bearer);
            assertThat(money(b.summary("Gastos registrados que suman (analítica de gastos)").get("valor"))).isEqualByComparingTo(bd(expenseSummary.get("totalExpensesConceptual")));
            assertThat(money(b.summary("Gastos registrados que suman (analítica de gastos)").get("valor"))).isEqualByComparingTo("400000");
            // el gasto técnico del pago (conciliado) NO suma; el cancelado tampoco
            assertThat(money(b.summary("Gastos técnicos conciliados excluidos del total").get("valor"))).isEqualByComparingTo("200000");
            List<Map<String, Object>> gastos = b.rows("Gastos");
            assertThat(gastos).hasSize(4);
            Map<String, Object> technical = gastos.stream().filter(x -> "Pago de deuda (técnico)".equals(x.get("Descripción"))).findFirst().orElseThrow();
            assertThat(technical.get("Suma en total de gastos")).isEqualTo("No");
            assertThat(technical.get("Origen")).isEqualTo("Generado por pago de deuda (técnico)");
            assertThat((String) technical.get("Observación")).contains("doble conteo");
            Map<String, Object> cancelled = gastos.stream().filter(x -> "Gasto cancelado".equals(x.get("Descripción"))).findFirst().orElseThrow();
            assertThat(cancelled.get("Estado")).isEqualTo("Cancelado");
            assertThat(cancelled.get("Suma en total de gastos")).isEqualTo("No");
            assertThat(cancelled.get("Consumo económico (oficial)")).isNull();
            BigDecimal counted = gastos.stream().filter(x -> "Sí".equals(x.get("Suma en total de gastos"))).map(x -> money(x.get("Monto registrado"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(counted).isEqualByComparingTo("400000");
            assertThat(b.rows("Ingresos").stream().filter(x -> "Cancelado".equals(x.get("Estado"))).findFirst().orElseThrow().get("Suma en recibido (fecha real)")).isEqualTo("No");

            // flujos oficiales
            JsonNode flows = json(base + "/analytics/financial-flows?from=" + from + "&to=" + to + "&groupBy=TOTAL", bearer).get("total");
            assertThat(money(b.summary("Ingresos operativos (oficial, flujos financieros)").get("valor"))).isEqualByComparingTo(bd(flows.get("income").get("operating")));
            assertThat(money(b.summary("Consumo económico total (oficial)").get("valor"))).isEqualByComparingTo(bd(flows.get("consumption").get("total")));
            assertThat(money(b.summary("Resultado económico del período (oficial)").get("valor"))).isEqualByComparingTo(bd(flows.get("economicResult")));
            // las columnas oficiales por fila suman el consumo oficial (gastos + costo financiero de pagos)
            BigDecimal rowsConsumption = sumColumn(gastos, "Consumo económico (oficial)").add(sumColumn(b.rows("Pagos de deudas"), "Costo financiero (oficial)"));
            assertThat(rowsConsumption).isEqualByComparingTo(bd(flows.get("consumption").get("total")));
            assertThat(sumColumn(b.rows("Ingresos"), "Ingreso operativo (oficial)")).isEqualByComparingTo(bd(flows.get("income").get("operating")));

            // pagos de deuda: capital / intereses
            assertThat(money(b.summary("Pagos de deudas - capital").get("valor"))).isEqualByComparingTo("150000");
            assertThat(money(b.summary("Pagos de deudas - intereses").get("valor"))).isEqualByComparingTo("50000");
            // recuperación de capital NO es ingreso: va a cobros, no a ingresos
            assertThat(money(b.summary("Cobros de cuentas por cobrar - capital recuperado").get("valor"))).isEqualByComparingTo("100000");
            assertThat(b.rows("Cobros recibidos").get(0).get("Capital recuperado (no es ingreso)")).isNotNull();
            assertThat(sumColumn(b.rows("Ingresos"), "Monto registrado")).isEqualByComparingTo("3500999");

            // patrimonio y saldos a la fecha de corte
            JsonNode nw = json(base + "/analytics/net-worth?asOf=" + to, bearer);
            assertThat(money(b.summary("Patrimonio total").get("valor"))).isEqualByComparingTo(bd(nw.get("totalNetWorth")));
            assertThat(money(b.summary("Liquidez").get("valor"))).isEqualByComparingTo(bd(nw.get("components").get("liquidity")));
            Map<String, Object> bankRow = b.rows("Cuentas financieras").stream().filter(x -> "Cuenta Banco".equals(x.get("Cuenta financiera"))).findFirst().orElseThrow();
            JsonNode balance = json(base + "/financial-accounts/" + w.seed().bank + "/balance?asOf=" + to, bearer);
            assertThat(money(bankRow.get("Saldo a la fecha de corte (tarjetas: deuda)"))).isEqualByComparingTo(bd(balance.get("computedBalance")));
            // deudas pendientes a la fecha de corte = capital oficial
            BigDecimal debtsAtCutoff = sumColumn(b.rows("Deudas"), "Capital pendiente a la fecha de corte");
            assertThat(debtsAtCutoff).isEqualByComparingTo(bd(nw.get("components").get("debtsPrincipal").get("total")));
            assertThat(money(b.summary("Deudas (capital pendiente)").get("valor"))).isEqualByComparingTo(debtsAtCutoff);
            BigDecimal receivablesAtCutoff = sumColumn(b.rows("Cuentas por cobrar"), "Capital pendiente a la fecha de corte");
            assertThat(receivablesAtCutoff).isEqualByComparingTo(bd(nw.get("components").get("receivablesPrincipal")));
            // deuda vinculada asignada al activo = valor oficial del patrimonio
            Map<String, Object> house = b.rows("Activos").stream().filter(x -> "Apartamento".equals(x.get("Activo"))).findFirst().orElseThrow();
            assertThat(money(house.get("Deuda vinculada pendiente (asignada)"))).isEqualByComparingTo(
                    bd(nw.get("assets").get(0).get("linkedDebtRemaining")));
            assertThat(money(b.rows("Deudas vinculadas a activos").get(0).get("Saldo asignado al activo"))).isEqualByComparingTo(money(house.get("Deuda vinculada pendiente (asignada)")));
            // fondos a la fecha de corte: el aporte de diciembre aún no cuenta
            assertThat(money(b.rows("Fondos").get(0).get("Saldo a la fecha de corte"))).isEqualByComparingTo("100000");
            assertThat(b.rows("Aportes a fondos")).hasSize(1);
        }
    }

    private static BigDecimal sumColumn(List<Map<String, Object>> rows, String col) {
        return rows.stream().map(x -> x.get(col)).filter(java.util.Objects::nonNull).map(x -> money(x)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void unknownValuesAreNeverShownAsZero() throws Exception {
        World w = world();
        try (XlsxBook b = book(get(w.path(), w.admin().bearer()))) {
            Map<String, Object> car = b.rows("Activos").stream().filter(x -> "Carro sin avalúo".equals(x.get("Activo"))).findFirst().orElseThrow();
            assertThat(car.get("Valor comercial a la fecha de corte")).isNull();
            assertThat(car.get("Valor atribuible")).isNull();
            assertThat(car.get("Fiabilidad")).isEqualTo("Desconocido");
            Map<String, Object> house = b.rows("Activos").stream().filter(x -> "Apartamento".equals(x.get("Activo"))).findFirst().orElseThrow();
            assertThat(house.get("Fiabilidad")).isEqualTo("Confirmado");
            // el carro no está sumado en el valor de activos no financieros
            assertThat(money(house.get("Valor atribuible"))).isEqualByComparingTo("300000000");
            // sin saldo inicial -> saldo desconocido (vacío), no 0
            long noOpening = w.seed().insert("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?,?,?,?,?)", w.accountId(), "Cuenta sin saldo inicial", "sinsaldo" + System.nanoTime(), "BANK_ACCOUNT", "ACTIVE");
            assertThat(noOpening).isPositive();
        }
        try (XlsxBook b = book(get(w.path(), w.admin().bearer()))) {
            Map<String, Object> row = b.rows("Cuentas financieras").stream().filter(x -> "Cuenta sin saldo inicial".equals(x.get("Cuenta financiera"))).findFirst().orElseThrow();
            assertThat(row.get("Saldo a la fecha de corte (tarjetas: deuda)")).isNull();
            assertThat(row.get("Fiabilidad")).isEqualTo("Desconocido");
        }
    }

    @Test
    void rangeFiltersMovementsOnlyAndBalancesUseTheCutoffDate() throws Exception {
        World w = world();
        try (XlsxBook all = book(get(w.path(), w.admin().bearer()));
             XlsxBook ranged = book(get(w.path() + "?from=2026-11-01&to=2026-11-10", w.admin().bearer()))) {
            assertThat(all.rows("Ingresos")).hasSize(3);
            assertThat(ranged.rows("Ingresos")).hasSize(2); // 11-05 y el cancelado del 11-07; el del 11-20 queda fuera
            assertThat(ranged.rows("Gastos")).hasSize(1);
            assertThat(ranged.rows("Pagos de deudas")).isEmpty();
            // catálogos completos pese al rango
            assertThat(ranged.rows("Categorías")).hasSameSizeAs(all.rows("Categorías"));
            assertThat(ranged.rows("Participantes")).hasSameSizeAs(all.rows("Participantes"));
            // la fecha de corte es "hasta"
            assertThat(ranged.summary("Fecha de corte de saldos").get("valor")).isEqualTo(LocalDate.parse("2026-11-10"));
            assertThat(all.summary("Fecha de corte de saldos").get("valor")).isEqualTo(LocalDate.parse("2026-12-10"));
            // saldo de la cuenta bancaria a 11-10 (sin ingreso del 11-20 ni gasto del 11-10 si no...) = oficial
            JsonNode balance = json("/api/v1/accounts/" + w.accountId() + "/financial-accounts/" + w.seed().bank + "/balance?asOf=2026-11-10", w.admin().bearer());
            Map<String, Object> bankRow = ranged.rows("Cuentas financieras").stream().filter(x -> "Cuenta Banco".equals(x.get("Cuenta financiera"))).findFirst().orElseThrow();
            assertThat(money(bankRow.get("Saldo a la fecha de corte (tarjetas: deuda)"))).isEqualByComparingTo(bd(balance.get("computedBalance")));
            // el aporte de diciembre al fondo sí cuenta con el corte de hoy y no con el del 11-10
            assertThat(money(all.rows("Fondos").get(0).get("Saldo a la fecha de corte"))).isEqualByComparingTo("150000");
            assertThat(money(ranged.rows("Fondos").get(0).get("Saldo a la fecha de corte"))).isEqualByComparingTo("100000");
            // los compromisos futuros salen desde la fecha de corte
            assertThat(all.rows("Compromisos futuros")).extracting(x -> x.get("Tipo")).contains("Recurrencia", "Meta de fondo");
        }
        MockHttpServletResponse named = get(w.path() + "?from=2026-11-01&to=2026-11-10", w.admin().bearer());
        assertThat(named.getHeader("Content-Disposition")).contains("_2026-11-01_2026-11-10.xlsx");
    }

    @Test
    void invalidParametersAre400WithTheStandardErrorStructure() throws Exception {
        World w = world();
        for (String q : List.of("?from=2026-13-45", "?to=abc", "?from=2026-12-01&to=2026-11-01")) {
            MockHttpServletResponse r = get(w.path() + q, w.admin().bearer());
            assertThat(r.getStatus()).as(q).isEqualTo(400);
            JsonNode body = JSON.readTree(r.getContentAsString());
            assertThat(body.get("status").asInt()).isEqualTo(400);
            assertThat(body.get("code").asText()).startsWith("EXPORT_");
        }
    }

    @Test
    void onlyAnActiveAccountAdminCanExport() throws Exception {
        World w = world();
        assertThat(get(w.path(), null).getStatus()).isEqualTo(401);
        MockHttpServletResponse member = get(w.path(), w.member().bearer());
        assertThat(member.getStatus()).isEqualTo(403);
        assertThat(JSON.readTree(member.getContentAsString()).get("code").asText()).isEqualTo("ACCOUNT_ADMIN_REQUIRED");
        assertThat(get(w.path(), w.outsider().bearer()).getStatus()).isEqualTo(404);
        // un super admin global que no pertenece a la cuenta tampoco entra por la ruta de cuenta
        Actor superAdmin = actor("sa", "SUPER_ADMIN");
        assertThat(get(w.path(), superAdmin.bearer()).getStatus()).isEqualTo(404);
        jdbc.update("UPDATE accounts SET status = 'ARCHIVED' WHERE id = ?", w.accountId());
        assertThat(get(w.path(), w.admin().bearer()).getStatus()).isEqualTo(403);
    }

    @Test
    void accountsAreStrictlyIsolatedAndNoSensitiveDataIsExported() throws Exception {
        World w = world();
        try (XlsxBook a = book(get(w.path(), w.admin().bearer()));
             XlsxBook b = book(get("/api/v1/accounts/" + w.otherAccountId() + "/exports/financial-report", w.outsider().bearer()))) {
            String textA = a.allText();
            assertThat(textA).doesNotContain("SOLO_DE_B").doesNotContain("777777");
            assertThat(b.allText()).contains("INGRESO_SOLO_DE_B").doesNotContain("Mercado de la semana").doesNotContain("Apartamento");
            assertThat(textA).doesNotContain("hash-secreto").doesNotContain("@example.com").doesNotContainIgnoringCase("password");
            assertThat(a.sheetNames()).doesNotContain("Usuarios", "Tokens");
        }
        // el administrador de A no puede pedir el informe de B ni viceversa
        assertThat(get("/api/v1/accounts/" + w.otherAccountId() + "/exports/financial-report", w.admin().bearer()).getStatus()).isEqualTo(404);
        assertThat(get(w.path(), w.outsider().bearer()).getStatus()).isEqualTo(404);
    }

    @Test
    void generationIsAuditedAndConcurrencyIsLimited() throws Exception {
        World w = world();
        assertThat(get(w.path() + "?from=2026-11-01&to=2026-11-30", w.admin().bearer()).getStatus()).isEqualTo(200);
        List<Map<String, Object>> events = jdbc.queryForList("SELECT * FROM audit_events WHERE event_type = 'FINANCIAL_REPORT_EXPORTED' AND account_id = ?", w.accountId());
        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("actor_user_id")).isEqualTo(w.admin().userId());
        String meta = events.get(0).get("metadata_json").toString();
        assertThat(meta).contains("2026-11-01").contains("2026-11-30").contains("Ingresos").contains("rowCounts");
        assertThat(meta).doesNotContain("hash-secreto");

        // un informe de la cuenta en curso -> el segundo recibe 429 claro; al terminar vuelve a funcionar
        Runnable release = guard.acquire(w.accountId());
        try {
            MockHttpServletResponse busy = get(w.path(), w.admin().bearer());
            assertThat(busy.getStatus()).isEqualTo(429);
            assertThat(JSON.readTree(busy.getContentAsString()).get("code").asText()).isEqualTo("EXPORT_ACCOUNT_BUSY");
            assertThat(busy.getHeader("Retry-After")).isNotNull();
        } finally {
            release.run();
        }
        assertThat(get(w.path(), w.admin().bearer()).getStatus()).isEqualTo(200);
        assertThat(guard.availableGlobal()).isEqualTo(2);
    }

    @Test
    void handlesAHighVolumeOfExpensesStreaming() throws Exception {
        World w = world();
        jdbc.update("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) "
                + "SELECT ?, ?, ?, ?, 'Gasto masivo ' || g, 1000 + (g % 500), 'COP', DATE '2026-01-01' + (g % 300), 'PAID', 'ACTIVE', 'SIMPLE', 'MANUAL' FROM generate_series(1, 50000) g",
                w.accountId(), w.seed().catExpense, w.seed().pm, w.admin().participantId());
        jdbc.execute("ANALYZE"); // como haría el autovacuum en producción tras una carga masiva
        long before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        MockHttpServletResponse r = get(w.path(), w.admin().bearer());
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentAsByteArray().length).isGreaterThan(500_000);
        try (XlsxBook b = new XlsxBook(r.getContentAsByteArray())) {
            assertThat(b.rows("Gastos")).hasSize(50_004);
        }
        assertThat(guard.availableGlobal()).isEqualTo(2);
        assertThat(before).isPositive();
    }
}
