package com.easyfinance.debts.application.usecase;

import com.easyfinance.analytics.application.port.in.GetIncomesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.imports.application.port.in.ImportBatchPort;
import com.easyfinance.imports.application.response.ImportBatchView;
import com.easyfinance.imports.domain.model.ImportType;
import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.CreateIncomeCommand;
import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.income.application.port.in.AssignIncomePeriodPort;
import com.easyfinance.income.application.port.in.CancelIncomePort;
import com.easyfinance.income.application.port.in.CreateIncomePort;
import com.easyfinance.income.application.port.in.ListIncomesPort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.IncomeResponse;
import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.PageQuery;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Corrección retroactiva de períodos de ingresos (ciclo 15 -> 14: el período es el mes/año en que TERMINA). Datos sintéticos, PostgreSQL real.
 * Un ingreso cuenta exactamente una vez en su período efectivo (explícito prevalece; automático por la ventana de su fecha) en todos los consumidores,
 * y trasladarlo no toca importe, fecha, cuenta financiera, liquidez ni patrimonio.
 */
class IngresosPeriodosRetroactivoIT extends InterestOnlyITSupport {

    @Autowired CreateIncomePort createIncomePort;
    @Autowired ListIncomesPort listIncomesPort;
    @Autowired CancelIncomePort cancelIncomePort;
    @Autowired AssignIncomePeriodPort assignPort;
    @Autowired GetMonthlySummaryPort monthlySummaryPort;
    @Autowired GetIncomesByCategoryPort incomesByCategoryPort;
    @Autowired ImportBatchPort importBatchPort;
    @Autowired PeriodResolutionService periodResolution;

    @AfterEach
    void clearKey() {
        RequestIdempotencyContext.clear();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private Fx cycleFixture() {
        Fx fx = fixture();
        jdbc.update("INSERT INTO account_period_configs (account_id, cycle_start_day, effective_year, effective_month) VALUES (?,?,?,?)", fx.accountId(), 15, 2020, 1);
        // the fixture's own income (2026-05-02) is irrelevant here: move it away from the periods under test
        jdbc.update("DELETE FROM incomes WHERE account_id = ?", fx.accountId());
        return fx;
    }

    private IncomeResponse income(Fx fx, String amount, LocalDate date, FinancialPeriodChoice period) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return createIncomePort.createIncome(new CreateIncomeCommand(fx.accountId(), null, fx.catIncome(), "Ingreso sintético", cop(amount), date, null, period));
    }

    private IncomeResponse assign(Fx fx, long id, FinancialPeriodChoice choice) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return assignPort.assignPeriod(new AssignIncomePeriodCommand(fx.accountId(), id, choice));
    }

    private List<Long> list(Fx fx, Integer year, Integer month, IncomeBasis basis) {
        currentUser.set(fx.partA());
        return listIncomesPort.listIncomes(new ListIncomesQuery(fx.accountId(), year, month, null, null, null, null, null, null,
                PageQuery.of(0, 200), null, PeriodType.FINANCIAL_CYCLE, null, basis, null, null)).content().stream().map(IncomeResponse::id).toList();
    }

    private BigDecimal monthlyAssigned(Fx fx, int year, int month) {
        currentUser.set(fx.partA());
        return monthlySummaryPort.getMonthlySummary(new MonthlyAnalyticsQuery(fx.accountId(), year, month, PeriodType.FINANCIAL_CYCLE, null)).assignedIncome();
    }

    private BigDecimal categoryAssigned(Fx fx, String from, String to) {
        currentUser.set(fx.partA());
        var r = incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(fx.accountId(), LocalDate.parse(from), LocalDate.parse(to), null, null, IncomeStatus.ACTIVE,
                com.easyfinance.analytics.application.query.CategoryAggregationLevel.LEAF, IncomeBasis.ASSIGNED));
        return r.items().stream().map(i -> i.amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String frozen(Fx fx, long id) {
        return jdbc.queryForObject("SELECT income_date || '|' || amount || '|' || account_id || '|' || COALESCE(financial_account_id::text, '-') || '|' || status FROM incomes WHERE id = ?", String.class, id);
    }

    private String liquiditySignature(Fx fx) {
        return jdbc.queryForObject("SELECT COALESCE(md5(string_agg(t::text, '|' ORDER BY t::text)), '') FROM v_liquidity_movements_v2 t WHERE t.account_id = ?", String.class, fx.accountId());
    }

    // ------------------------------------------------------------------------------------------ 1) equivalence

    @Test
    void sqlRuleMatchesTheOfficialResolverForEveryDayFrom2022To2028() {
        PeriodResolver resolver = PeriodResolver.operative(List.of(new com.easyfinance.periods.domain.CycleConfig(YearMonth.of(2020, 1), 15)));
        var rows = jdbc.queryForList("SELECT d::date AS d, CASE WHEN extract(day FROM d) >= 15 THEN to_char(d + interval '1 month', 'YYYY-MM') ELSE to_char(d, 'YYYY-MM') END AS label "
                + "FROM generate_series(DATE '2022-01-01', DATE '2028-12-31', interval '1 day') d");
        assertThat(rows).hasSize(2557);
        for (var row : rows) {
            LocalDate d = ((Date) row.get("d")).toLocalDate();
            assertThat(resolver.labelOf(d).toString()).as(d.toString()).isEqualTo(row.get("label"));
        }
        // the seven reference cases
        assertThat(resolver.labelOf(LocalDate.of(2026, 12, 14))).isEqualTo(YearMonth.of(2026, 12));
        for (LocalDate d : List.of(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 14))) {
            assertThat(resolver.labelOf(d)).as(d.toString()).isEqualTo(YearMonth.of(2027, 1));
        }
        assertThat(resolver.labelOf(LocalDate.of(2027, 1, 15))).isEqualTo(YearMonth.of(2027, 2));
        // the account's operative resolver (as stored by the configuration) is the same
        Fx fx = cycleFixture();
        PeriodResolver operative = periodResolution.operative(fx.accountId());
        for (LocalDate d = LocalDate.of(2022, 1, 1); !d.isAfter(LocalDate.of(2028, 12, 31)); d = d.plusDays(1)) {
            assertThat(operative.labelOf(d)).isEqualTo(resolver.labelOf(d));
        }
    }

    // ------------------------------------------------------------------------------------------ 2) every consumer, once

    @Test
    void automaticExplicitCancelledAndImportedIncomesAppearExactlyOnceInTheirPeriodInEveryConsumer() throws Exception {
        Fx fx = cycleFixture();
        IncomeResponse dec14 = income(fx, "1000000", LocalDate.of(2026, 12, 14), null);
        IncomeResponse dec15 = income(fx, "2000000", LocalDate.of(2026, 12, 15), null);
        IncomeResponse dec20 = income(fx, "3000000", LocalDate.of(2026, 12, 20), null);
        IncomeResponse jan14 = income(fx, "4000000", LocalDate.of(2027, 1, 14), null);
        IncomeResponse jan15 = income(fx, "5000000", LocalDate.of(2027, 1, 15), null);
        IncomeResponse manual = income(fx, "6000000", LocalDate.of(2026, 12, 20), FinancialPeriodChoice.explicit(2026, 12)); // received in Jan's window, labelled Dec
        IncomeResponse cancelled = income(fx, "7000000", LocalDate.of(2026, 12, 21), null);
        currentUser.set(fx.partA());
        cancelIncomePort.cancelIncome(fx.accountId(), cancelled.id());

        // imported: the 20/12 income imported with an explicit January label, and one automatic
        byte[] file = workbook(fx, new String[]{"2026-12-10", "Importado con periodo", "%CAT%", "800000", "", "", "2027", "1"}, new String[]{"2026-12-16", "Importado automatico", "%CAT%", "900000", "", "", "", ""});
        ImportBatchView preview = importBatchPort.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.INCOMES, "ingresos.xlsx", file.length, file));
        importBatchPort.confirm(new ImportBatchPort.ConfirmCommand(fx.accountId(), ImportType.INCOMES, preview.batchId(), false, false, "it-key-" + preview.batchId()));
        long importedExplicit = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND description = 'Importado con periodo'", Long.class, fx.accountId());
        long importedAuto = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND description = 'Importado automatico'", Long.class, fx.accountId());

        // list (ASSIGNED, financial cycle): Dec = 14/12 + manual; Jan = 15/12, 20/12, 14/01, imported (both); Feb = 15/01
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(dec14.id(), manual.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(dec15.id(), dec20.id(), jan14.id(), importedExplicit, importedAuto);
        assertThat(list(fx, 2027, 2, IncomeBasis.ASSIGNED)).containsExactly(jan15.id());
        // monthly summary (assignedIncome)
        assertThat(monthlyAssigned(fx, 2026, 12)).isEqualByComparingTo("7000000");
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo("10700000"); // 2M + 3M + 4M + 0.8M + 0.9M
        // category breakdown ASSIGNED over the period windows
        assertThat(categoryAssigned(fx, "2026-11-15", "2026-12-14")).isEqualByComparingTo("7000000");
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("10700000");
        assertThat(categoryAssigned(fx, "2027-01-15", "2027-02-14")).isEqualByComparingTo("5000000");
        // a cancelled income never appears
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).doesNotContain(cancelled.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).doesNotContain(cancelled.id());
    }

    // ------------------------------------------------------------------------------------------ 3) move A -> B and back

    @Test
    void movingAnIncomeBetweenPeriodsAppearsOnceInTheTargetAndLeavesMoneyUntouched() {
        Fx fx = cycleFixture();
        IncomeResponse a = income(fx, "2500000.50", LocalDate.of(2026, 12, 14), null); // Dec 2026
        income(fx, "100000", LocalDate.of(2026, 12, 20), null);                          // Jan 2027
        String frozenBefore = frozen(fx, a.id());
        String liquidityBefore = liquiditySignature(fx);
        BigDecimal totalBefore = jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ?", BigDecimal.class, fx.accountId());
        long auditBefore = count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'");

        assign(fx, a.id(), FinancialPeriodChoice.explicit(2027, 1));
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).doesNotContain(a.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).containsOnlyOnce(a.id());
        assertThat(monthlyAssigned(fx, 2026, 12)).isEqualByComparingTo("0");
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo("2600000.50");
        assertThat(categoryAssigned(fx, "2026-11-15", "2026-12-14")).isEqualByComparingTo("0");
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("2600000.50");
        assertThat(frozen(fx, a.id())).isEqualTo(frozenBefore);
        assertThat(liquiditySignature(fx)).isEqualTo(liquidityBefore);
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ?", BigDecimal.class, fx.accountId())).isEqualByComparingTo(totalBefore);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'")).isEqualTo(auditBefore + 1);

        // back to automatic: returns to December, once
        assign(fx, a.id(), FinancialPeriodChoice.AUTO);
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).containsOnlyOnce(a.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).doesNotContain(a.id());
        assertThat(monthlyAssigned(fx, 2026, 12)).isEqualByComparingTo("2500000.50");
        assertThat(frozen(fx, a.id())).isEqualTo(frozenBefore);
        assertThat(liquiditySignature(fx)).isEqualTo(liquidityBefore);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'")).isEqualTo(auditBefore + 1);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_CLEARED'")).isEqualTo(1);
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------ 5) financial year change

    @Test
    void financialYearFilterRunsFromJanuaryPeriodStartToDecemberPeriodEndNotCalendarYear() {
        Fx fx = cycleFixture();
        IncomeResponse dec14y26 = income(fx, "1000000", LocalDate.of(2026, 12, 14), null); // Dec 2026
        IncomeResponse dec15y26 = income(fx, "2000000", LocalDate.of(2026, 12, 15), null); // Jan 2027
        IncomeResponse dec20y26 = income(fx, "3000000", LocalDate.of(2026, 12, 20), null); // Jan 2027
        IncomeResponse mid = income(fx, "4000000", LocalDate.of(2027, 6, 30), null);       // Jun/Jul
        IncomeResponse dec14y27 = income(fx, "5000000", LocalDate.of(2027, 12, 14), null); // Dec 2027
        IncomeResponse dec15y27 = income(fx, "6000000", LocalDate.of(2027, 12, 15), null); // Jan 2028
        IncomeResponse explicit = income(fx, "7000000", LocalDate.of(2027, 12, 30), FinancialPeriodChoice.explicit(2027, 12));

        assertThat(list(fx, 2027, null, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(dec15y26.id(), dec20y26.id(), mid.id(), dec14y27.id(), explicit.id());
        assertThat(list(fx, 2026, null, IncomeBasis.ASSIGNED)).containsExactly(dec14y26.id());
        assertThat(list(fx, 2028, null, IncomeBasis.ASSIGNED)).containsExactly(dec15y27.id());
        // the category breakdown asked from the start of January's period to the end of December's period
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-12-14")).isEqualByComparingTo("21000000");
        // no income is lost or duplicated across the three financial years
        List<Long> all = new ArrayList<>();
        for (int y : new int[]{2026, 2027, 2028}) all.addAll(list(fx, y, null, IncomeBasis.ASSIGNED));
        assertThat(all).hasSize(7).doesNotHaveDuplicates();
    }

    // ------------------------------------------------------------------------------------------ one membership criterion

    private BigDecimal bridgeAssigned(Fx fx, String from, String to) {
        currentUser.set(fx.partA());
        return incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(fx.accountId(), LocalDate.parse(from), LocalDate.parse(to), null, null, IncomeStatus.ACTIVE,
                com.easyfinance.analytics.application.query.CategoryAggregationLevel.LEAF, IncomeBasis.ASSIGNED)).incomeBridge().assigned();
    }

    @Test
    void partialAndFullRangesTreatAutomaticAndManualIncomesOfTheSamePeriodAlike() {
        Fx fx = cycleFixture();
        income(fx, "1000000", LocalDate.of(2026, 12, 15), null);                                          // Jan 2027 AUTO
        income(fx, "2000000", LocalDate.of(2026, 12, 20), null);                                          // Jan 2027 AUTO
        income(fx, "4000000", LocalDate.of(2026, 12, 10), FinancialPeriodChoice.explicit(2027, 1));       // Jan 2027 MANUAL (received in Dec window)
        income(fx, "8000000", LocalDate.of(2027, 1, 10), FinancialPeriodChoice.explicit(2027, 1));        // Jan 2027 MANUAL
        income(fx, "16000000", LocalDate.of(2026, 12, 12), null);                                         // Dec 2026 AUTO
        // full period: everything of Jan 2027, whatever the mode
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("15000000");
        assertThat(bridgeAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("15000000");
        // partial range 20/12-31/12: the window of Jan starts on 15/12, so NO income of Jan 2027 enters (AUTO or MANUAL)
        assertThat(categoryAssigned(fx, "2026-12-20", "2026-12-31")).isEqualByComparingTo("0");
        assertThat(bridgeAssigned(fx, "2026-12-20", "2026-12-31")).isEqualByComparingTo("0");
        // a range that contains 15/12 takes all of Jan 2027 (even incomes received after the range end) and nothing of Dec 2026
        assertThat(categoryAssigned(fx, "2026-12-15", "2026-12-15")).isEqualByComparingTo("15000000");
        assertThat(categoryAssigned(fx, "2026-12-01", "2026-12-16")).isEqualByComparingTo("15000000");
        // Dec 2026 window starts on 15/11: only the AUTO income of Dec enters in a range containing 15/11
        assertThat(categoryAssigned(fx, "2026-11-15", "2026-11-30")).isEqualByComparingTo("16000000");
        assertThat(categoryAssigned(fx, "2026-11-16", "2026-12-14")).isEqualByComparingTo("0");
    }

    @Test
    void everyConsumerGivesTheSameTotalForTheSameFinancialPeriod() {
        Fx fx = cycleFixture();
        income(fx, "1000000", LocalDate.of(2026, 12, 15), null);                                          // Jan AUTO
        income(fx, "2000000", LocalDate.of(2027, 1, 14), null);                                           // Jan AUTO
        income(fx, "4000000", LocalDate.of(2026, 12, 10), FinancialPeriodChoice.explicit(2027, 1));       // Jan MANUAL
        income(fx, "8000000", LocalDate.of(2026, 12, 20), FinancialPeriodChoice.explicit(2027, 2));       // would be Jan by date, shifted to Feb
        IncomeResponse cancelled = income(fx, "16000000", LocalDate.of(2026, 12, 25), null);
        currentUser.set(fx.partA());
        cancelIncomePort.cancelIncome(fx.accountId(), cancelled.id());
        BigDecimal expected = new BigDecimal("7000000");
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo(expected);
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo(expected);
        assertThat(bridgeAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo(expected);
        BigDecimal listed = list(fx, 2027, 1, IncomeBasis.ASSIGNED).stream()
                .map(id -> jdbc.queryForObject("SELECT amount FROM incomes WHERE id = ?", BigDecimal.class, id)).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(listed).isEqualByComparingTo(expected);
        assertThat(monthlyAssigned(fx, 2027, 2)).isEqualByComparingTo("8000000");
        assertThat(categoryAssigned(fx, "2027-01-15", "2027-02-14")).isEqualByComparingTo("8000000");
    }

    // ------------------------------------------------------------------------------------------ import helper

    private byte[] workbook(Fx fx, String[]... rows) throws Exception {
        String category = jdbc.queryForObject("SELECT name FROM categories WHERE id = ?", String.class, fx.catIncome());
        String[] headers = {"Fecha (yyyy-MM-dd)", "Descripcion", "Categoria", "Monto", "Participante", "Estado", "Anio periodo", "Mes periodo"};
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Ingresos");
            Row h = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) h.createCell(i).setCellValue(headers[i]);
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    String value = rows[r][c].replace("%CAT%", category);
                    if (!value.isEmpty()) row.createCell(c).setCellValue(value);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
