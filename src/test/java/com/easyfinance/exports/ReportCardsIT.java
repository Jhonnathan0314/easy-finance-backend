package com.easyfinance.exports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contraste de la hoja «Tarjetas de crédito» con el módulo Tarjetas (GET /cards/simple): mismas cifras de deuda, cupo y próximos pagos, con tarjetas
 * con y sin cuenta financiera vinculada, con liquidaciones y con una tarjeta inactiva que no debe sumar.
 */
class ReportCardsIT extends ExportsITSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private long card(long accountId, String name, String status) {
        return jdbc.queryForObject("INSERT INTO payment_methods (account_id, name, normalized_name, type, status) VALUES (?,?,?,'CREDIT_CARD',?) RETURNING id", Long.class,
                accountId, name, name.toLowerCase() + System.nanoTime(), status);
    }

    private long linkedFinancialAccount(long accountId, long cardId, String name) {
        long fa = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?,?,?,'CREDIT_CARD','ACTIVE') RETURNING id", Long.class, accountId, name, name.toLowerCase() + System.nanoTime());
        jdbc.update("INSERT INTO payment_method_account_links (account_id, payment_method_id, financial_account_id, effective_from, status) VALUES (?,?,?,?, 'ACTIVE')", accountId, cardId, fa, LocalDate.parse("2026-01-01"));
        return fa;
    }

    private void terms(long accountId, long cardId, Long financialAccountId, int limit, int cutDay, int dueDay) {
        jdbc.update("INSERT INTO card_terms (account_id, financial_account_id, payment_method_id, effective_from, credit_limit, cut_rule, cut_day, due_rule, due_day, ea_rate, source, idempotency_key, request_hash) "
                + "VALUES (?,?,?,?,?,'FIXED_DAY',?,'FIXED_DAY',?,28.5,'DECLARED',?, 'h')", accountId, financialAccountId, cardId, LocalDate.parse("2026-01-01"), limit, cutDay, dueDay, "t-" + cardId + "-" + System.nanoTime());
    }

    private long charge(long accountId, long participant, long categoryId, long cardId, int amount, String date, String paymentState, String status) {
        return jdbc.queryForObject("INSERT INTO expenses (account_id, category_id, payment_method_id, participant_id, description, amount, currency, expense_date, payment_state, status, expense_type, source_type) "
                + "VALUES (?,?,?,?,?,?,'COP',?,?,?,'SIMPLE','MANUAL') RETURNING id", Long.class, accountId, categoryId, cardId, participant, "Consumo " + amount, amount, LocalDate.parse(date), paymentState, status);
    }

    private static void same(Object actual, BigDecimal expected) {
        if (expected == null) {
            assertThat(actual).isNull();
        } else {
            assertThat(bd(actual)).isEqualByComparingTo(expected);
        }
    }

    private static boolean nul(JsonNode n, String f) {
        return n.path(f).isMissingNode() || n.path(f).isNull();
    }

    private static BigDecimal bd(Object o) {
        return o == null ? null : new BigDecimal(o.toString()).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String col, String estado) {
        return rows.stream().filter(r -> estado.equals(r.get("Estado"))).map(r -> bd(r.get(col))).filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void cardsSheetMatchesTheCardsModuleForLinkedUnlinkedSettledAndInactiveCards() throws Exception {
        Actor admin = actor("admin");
        long a = account("Cuenta tarjetas");
        join(a, admin, "ACCOUNT_ADMIN");
        long category = jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class, a, "Compras", "compras" + System.nanoTime(), "EXPENSE", "ACTIVE");
        long p = admin.participantId();

        // A: con cuenta financiera vinculada, con cierre (liquidación) pagado desde un banco
        long cardA = card(a, "Visa con cuenta", "ACTIVE");
        long faA = linkedFinancialAccount(a, cardA, "Cuenta tarjeta Visa");
        terms(a, cardA, faA, 5_000_000, 5, 20);
        charge(a, p, category, cardA, 300_000, "2026-11-20", "PENDING", "ACTIVE");
        charge(a, p, category, cardA, 200_000, "2026-12-08", "PENDING", "ACTIVE");
        long settled = charge(a, p, category, cardA, 150_000, "2026-11-10", "PAID", "ACTIVE");
        charge(a, p, category, cardA, 80_000, "2026-11-12", "PENDING", "CANCELLED");
        long bank = jdbc.queryForObject("INSERT INTO financial_accounts (account_id, name, normalized_name, kind, status) VALUES (?,?,?,'BANK_ACCOUNT','ACTIVE') RETURNING id", Long.class, a, "Banco", "banco" + System.nanoTime());
        jdbc.update("INSERT INTO card_settlements (account_id, financial_account_id, payment_method_id, settlement_date, amount, idempotency_key, request_hash) VALUES (?,?,?,?,150000,?, 'h')",
                a, bank, cardA, LocalDate.parse("2026-12-01"), "settle-" + settled + "-" + System.nanoTime());

        // B: SIN cuenta financiera vinculada (modelo simplificado), con dinero en bolsillo
        long cardB = card(a, "Master sin cuenta", "ACTIVE");
        terms(a, cardB, null, 2_000_000, 15, 28);
        charge(a, p, category, cardB, 100_000, "2026-12-01", "PENDING", "ACTIVE");
        charge(a, p, category, cardB, 50_000, "2026-11-02", "IN_POCKET", "ACTIVE");

        // C: activa sin condiciones (sin cupo ni corte): cifras parciales, nunca 0 inventado
        long cardC = card(a, "Tarjeta sin configurar", "ACTIVE");
        charge(a, p, category, cardC, 70_000, "2026-12-02", "PENDING", "ACTIVE");

        // D: inactiva ("cancelada"): se lista sin cifras y NO suma
        long cardD = card(a, "Tarjeta cancelada", "INACTIVE");
        terms(a, cardD, null, 9_000_000, 10, 25);
        charge(a, p, category, cardD, 999_999, "2026-11-15", "PENDING", "ACTIVE");

        String base = "/api/v1/accounts/" + a;
        MockHttpServletResponse official = get(base + "/cards/simple?asOf=2026-12-10", admin.bearer());
        assertThat(official.getStatus()).as(official.getContentAsString()).isEqualTo(200);
        JsonNode cards = JSON.readTree(official.getContentAsString()).get("cards");
        assertThat(cards).hasSize(3); // la inactiva no aparece en el módulo

        MockHttpServletResponse r = get(base + "/exports/financial-report", admin.bearer());
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        try (XlsxBook b = new XlsxBook(r.getContentAsByteArray())) {
            List<Map<String, Object>> rows = b.rows("Tarjetas de crédito");
            assertThat(rows).hasSize(4);
            BigDecimal debt = BigDecimal.ZERO;
            BigDecimal limit = BigDecimal.ZERO;
            BigDecimal available = BigDecimal.ZERO;
            for (JsonNode c : cards) {
                Map<String, Object> row = rows.stream().filter(x -> c.get("name").asText().equals(x.get("Tarjeta"))).findFirst().orElseThrow();
                assertThat(bd(row.get("Deuda a la fecha de corte"))).as(c.get("name").asText()).isEqualByComparingTo(bd(c.get("debtTotal").asText()));
                assertThat(bd(row.get("Dinero reservado"))).isEqualByComparingTo(bd(c.get("reserved").asText()));
                assertThat(bd(row.get("Pendiente por reservar"))).isEqualByComparingTo(bd(c.get("pendingToReserve").asText()));
                same(row.get("Día de corte"), nul(c, "cutDay") ? null : BigDecimal.valueOf(c.get("cutDay").asInt()));
                same(row.get("Día de pago"), nul(c, "paymentDay") ? null : BigDecimal.valueOf(c.get("paymentDay").asInt()));
                if (nul(c, "creditLimit")) {
                    assertThat(row.get("Cupo aprobado")).isNull();
                    assertThat(row.get("Cupo disponible")).isNull();
                    assertThat(row.get("Fiabilidad")).isEqualTo("Parcial");
                } else {
                    assertThat(bd(row.get("Cupo aprobado"))).isEqualByComparingTo(bd(c.get("creditLimit").asText()));
                    assertThat(bd(row.get("Cupo disponible"))).isEqualByComparingTo(bd(c.get("creditLimit").asText()).subtract(bd(c.get("debtTotal").asText())));
                    limit = limit.add(bd(c.get("creditLimit").asText()));
                    available = available.add(bd(c.get("creditLimit").asText()).subtract(bd(c.get("debtTotal").asText())));
                }
                for (String[] f : new String[][]{{"Próximo pago exigible", "nextPayment"}, {"Pago del ciclo abierto", "openCyclePayment"}}) {
                    same(row.get(f[0]), nul(c, f[1]) ? null : bd(c.get(f[1]).asText()));
                }
                assertThat(row.get("Fecha del próximo pago exigible")).isEqualTo(nul(c, "nextPaymentDate") ? null : LocalDate.parse(c.get("nextPaymentDate").asText()));
                assertThat(row.get("Fecha de pago del ciclo abierto")).isEqualTo(nul(c, "paymentDate") ? null : LocalDate.parse(c.get("paymentDate").asText()));
                assertThat(row.get("Próximo corte")).isEqualTo(nul(c, "nextCut") ? null : LocalDate.parse(c.get("nextCut").asText()));
                debt = debt.add(bd(c.get("debtTotal").asText()));
            }
            // cifras concretas esperadas: A = 300k + 200k (la liquidada de 150k y la cancelada no cuentan); B = 150k; C = 70k
            Map<String, Object> rowA = rows.stream().filter(x -> "Visa con cuenta".equals(x.get("Tarjeta"))).findFirst().orElseThrow();
            Map<String, Object> rowB = rows.stream().filter(x -> "Master sin cuenta".equals(x.get("Tarjeta"))).findFirst().orElseThrow();
            Map<String, Object> rowC = rows.stream().filter(x -> "Tarjeta sin configurar".equals(x.get("Tarjeta"))).findFirst().orElseThrow();
            Map<String, Object> rowD = rows.stream().filter(x -> "Tarjeta cancelada".equals(x.get("Tarjeta"))).findFirst().orElseThrow();
            assertThat(bd(rowA.get("Deuda a la fecha de corte"))).isEqualByComparingTo("500000");
            assertThat(bd(rowA.get("Cupo disponible"))).isEqualByComparingTo("4500000");
            assertThat(rowA.get("Cuenta financiera vinculada")).isEqualTo("Cuenta tarjeta Visa");
            assertThat((BigDecimal) rowA.get("Tasa efectiva anual")).isBetween(new BigDecimal("0.2849"), new BigDecimal("0.2851"));
            assertThat(bd(rowB.get("Deuda a la fecha de corte"))).isEqualByComparingTo("150000");
            assertThat(rowB.get("Cuenta financiera vinculada")).isEqualTo("Sin cuenta vinculada");
            assertThat(rowB.get("Dinero reservado")).isNotNull();
            assertThat(bd(rowC.get("Deuda a la fecha de corte"))).isEqualByComparingTo("70000");
            assertThat(rowC.get("Cupo disponible")).isNull();
            assertThat(rowD.get("Estado")).isEqualTo("Inactivo");
            assertThat(rowD.get("Deuda a la fecha de corte")).isNull();
            assertThat((String) rowD.get("Observaciones")).contains("no suma");

            // totales del Resumen = suma de las tarjetas activas del módulo; la inactiva (999.999) no suma
            assertThat(bd(b.summary("Deuda de tarjetas activas (módulo Tarjetas)").get("valor"))).isEqualByComparingTo(debt).isEqualByComparingTo("720000");
            assertThat(bd(b.summary("Cupo aprobado de tarjetas activas").get("valor"))).isEqualByComparingTo(limit).isEqualByComparingTo("7000000");
            assertThat(bd(b.summary("Cupo disponible de tarjetas activas").get("valor"))).isEqualByComparingTo(available);
            assertThat(b.summary("Cupo aprobado de tarjetas activas").get("fiabilidad")).isEqualTo("Parcial"); // una tarjeta sin cupo
            assertThat(bd(b.summary("Tarjetas activas (módulo Tarjetas)").get("valor"))).isEqualByComparingTo("3");
            // las liquidaciones siguen en su hoja y en el Resumen
            assertThat(sum(b.rows("Cierres de tarjetas"), "Monto pagado", "Activo")).isEqualByComparingTo("150000");
            assertThat(bd(b.summary("Cierres de tarjeta pagados").get("valor"))).isEqualByComparingTo("150000");
        }

        // con un corte anterior a hoy la deuda del módulo usa el estado actual: cifra parcial y observación explícita
        try (XlsxBook past = new XlsxBook(get(base + "/exports/financial-report?to=2026-11-30", admin.bearer()).getContentAsByteArray())) {
            Map<String, Object> rowA = past.rows("Tarjetas de crédito").stream().filter(x -> "Visa con cuenta".equals(x.get("Tarjeta"))).findFirst().orElseThrow();
            assertThat(rowA.get("Fiabilidad")).isEqualTo("Parcial");
            assertThat((String) rowA.get("Observaciones")).contains("estado actual");
            JsonNode pastCards = JSON.readTree(get(base + "/cards/simple?asOf=2026-11-30", admin.bearer()).getContentAsString()).get("cards");
            for (JsonNode c : pastCards) {
                if ("Visa con cuenta".equals(c.get("name").asText())) {
                    assertThat(bd(rowA.get("Deuda a la fecha de corte"))).isEqualByComparingTo(bd(c.get("debtTotal").asText()));
                }
            }
        }
    }
}
