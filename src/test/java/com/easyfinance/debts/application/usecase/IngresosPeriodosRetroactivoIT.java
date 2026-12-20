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
import com.easyfinance.income.application.command.AssignIncomePeriodsCommand;
import com.easyfinance.income.application.command.DuplicateIncomeCommand;
import com.easyfinance.income.application.command.UpdateIncomeCommand;
import com.easyfinance.income.application.port.in.DuplicateIncomePort;
import com.easyfinance.income.application.port.in.UpdateIncomePort;
import com.easyfinance.income.domain.model.IncomePeriodRule;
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
    @Autowired UpdateIncomePort updateIncomePort;
    @Autowired DuplicateIncomePort duplicateIncomePort;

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

    private BigDecimal bridgeAssigned(Fx fx, String from, String to) {
        currentUser.set(fx.partA());
        return incomesByCategoryPort.getIncomesByCategory(new IncomeBreakdownQuery(fx.accountId(), LocalDate.parse(from), LocalDate.parse(to), null, null, IncomeStatus.ACTIVE,
                com.easyfinance.analytics.application.query.CategoryAggregationLevel.LEAF, IncomeBasis.ASSIGNED)).incomeBridge().assigned();
    }

    private BigDecimal listedTotal(Fx fx, Integer year, Integer month) {
        return list(fx, year, month, IncomeBasis.ASSIGNED).stream()
                .map(id -> jdbc.queryForObject("SELECT amount FROM incomes WHERE id = ?", BigDecimal.class, id)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ------------------------------------------------------------------------------------------ 1) Java rule == SQL rule, every day 2020..2031

    @Test
    void javaRuleAndSqlRuleAgreeForEveryDayFrom2020To2031() {
        var rows = jdbc.queryForList("SELECT d::date AS d, EXTRACT(YEAR FROM (date_trunc('month', d) + interval '1 month'))::int AS y, "
                + "EXTRACT(MONTH FROM (date_trunc('month', d) + interval '1 month'))::int AS m FROM generate_series(DATE '2020-01-01', DATE '2031-12-31', interval '1 day') d");
        assertThat(rows).hasSize(4383); // includes 2024-02-29 and 2028-02-29
        for (var row : rows) {
            LocalDate d = ((Date) row.get("d")).toLocalDate();
            assertThat(IncomePeriodRule.automaticLabel(d)).as(d.toString()).isEqualTo(YearMonth.of((Integer) row.get("y"), (Integer) row.get("m")));
        }
        // first, 14th, 15th and last day of every month map to the next month; the year changes in December
        for (YearMonth ym = YearMonth.of(2020, 1); !ym.isAfter(YearMonth.of(2031, 12)); ym = ym.plusMonths(1)) {
            for (LocalDate d : List.of(ym.atDay(1), ym.atDay(14), ym.atDay(15), ym.atEndOfMonth())) {
                assertThat(IncomePeriodRule.automaticLabel(d)).isEqualTo(ym.plusMonths(1));
            }
        }
        assertThat(IncomePeriodRule.automaticLabel(LocalDate.of(2026, 12, 31))).isEqualTo(YearMonth.of(2027, 1));
        assertThat(IncomePeriodRule.automaticLabel(LocalDate.of(2024, 2, 29))).isEqualTo(YearMonth.of(2024, 3));
        assertThat(IncomePeriodRule.automaticLabel(LocalDate.of(2027, 2, 28))).isEqualTo(YearMonth.of(2027, 3));
    }

    // ------------------------------------------------------------------------------------------ 3) the real cases

    @Test
    void realCasesGetTheirReceptionMonthPlusOneWhateverTheDay() {
        Fx fx = cycleFixture();
        record Case(LocalDate date, int year, int month) {}
        for (Case c : List.of(new Case(LocalDate.of(2026, 12, 15), 2027, 1), new Case(LocalDate.of(2026, 12, 14), 2027, 1), new Case(LocalDate.of(2026, 12, 9), 2027, 1),
                new Case(LocalDate.of(2026, 12, 2), 2027, 1), new Case(LocalDate.of(2026, 11, 30), 2026, 12), new Case(LocalDate.of(2026, 11, 26), 2026, 12),
                new Case(LocalDate.of(2026, 11, 13), 2026, 12), new Case(LocalDate.of(2026, 11, 10), 2026, 12), new Case(LocalDate.of(2026, 10, 30), 2026, 11))) {
            IncomeResponse r = income(fx, "1000", c.date(), null);
            assertThat(r.financialPeriod().source()).isEqualTo("AUTO");
            assertThat(r.financialPeriod().year()).as(c.date().toString()).isEqualTo(c.year());
            assertThat(r.financialPeriod().month()).as(c.date().toString()).isEqualTo(c.month());
            assertThat(r.suggestedPeriod().month()).isEqualTo(c.month());
            // the window is the one of the LABEL (cycle 15 -> 14), never the cycle that contains the date
            assertThat(r.financialPeriod().windowStart()).isEqualTo(LocalDate.of(c.year(), c.month(), 1).minusMonths(1).withDayOfMonth(15));
            assertThat(r.financialPeriod().windowEnd()).isEqualTo(LocalDate.of(c.year(), c.month(), 14));
            assertThat(r.incomeDate()).isEqualTo(c.date());
        }
    }

    // ------------------------------------------------------------------------------------------ 2) mandatory example in every consumer

    private void exampleInEveryConsumer(int receptionYear, int receptionMonth) {
        Fx fx = cycleFixture();
        YearMonth reception = YearMonth.of(receptionYear, receptionMonth);
        YearMonth label = reception.plusMonths(1);
        List<Long> ids = new ArrayList<>();
        for (int day : new int[]{1, 10, 14, 15, 20, 31}) {
            if (day <= reception.lengthOfMonth()) ids.add(income(fx, "1000000", reception.atDay(day), null).id());
        }
        // neighbours that must NOT enter: previous and next reception months
        income(fx, "7", reception.minusMonths(1).atDay(15), null);
        income(fx, "9", reception.plusMonths(1).atDay(1), null);
        IncomeResponse cancelled = income(fx, "500000", reception.atDay(5), null);
        currentUser.set(fx.partA());
        cancelIncomePort.cancelIncome(fx.accountId(), cancelled.id());

        BigDecimal expected = new BigDecimal("1000000").multiply(BigDecimal.valueOf(ids.size()));
        assertThat(list(fx, label.getYear(), label.getMonthValue(), IncomeBasis.ASSIGNED)).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(list(fx, reception.getYear(), reception.getMonthValue(), IncomeBasis.ASSIGNED)).doesNotContainAnyElementsOf(ids);
        assertThat(monthlyAssigned(fx, label.getYear(), label.getMonthValue())).isEqualByComparingTo(expected);
        assertThat(monthlyAssigned(fx, reception.getYear(), reception.getMonthValue())).isEqualByComparingTo("7");
        LocalDate from = label.minusMonths(1).atDay(15), to = label.atDay(14);
        assertThat(categoryAssigned(fx, from.toString(), to.toString())).isEqualByComparingTo(expected);
        assertThat(bridgeAssigned(fx, from.toString(), to.toString())).isEqualByComparingTo(expected);
        assertThat(listedTotal(fx, label.getYear(), label.getMonthValue())).isEqualByComparingTo(expected);
        // no omissions or duplicates: the periods around add up to the table total of active incomes
        BigDecimal all = jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ? AND status = 'ACTIVE'", BigDecimal.class, fx.accountId());
        assertThat(categoryAssigned(fx, reception.minusMonths(1).atDay(15).toString(), label.plusMonths(1).atDay(14).toString())).isEqualByComparingTo(all);
    }

    @Test
    void incomesOfOctoberAreAllNovemberInEveryConsumer() {
        exampleInEveryConsumer(2026, 10);
    }

    @Test
    void incomesOfDecemberAreAllJanuaryOfTheNextYearInEveryConsumer() {
        exampleInEveryConsumer(2026, 12);
    }

    // ------------------------------------------------------------------------------------------ 4) manual prevails, back to AUTO, edit, duplicate, cancel, import, bulk

    @Test
    void manualPrevailsOverTheRuleAndAutoRestoresItAcrossCreateEditDuplicateCancelBulkAndImport() throws Exception {
        Fx fx = cycleFixture();
        IncomeResponse auto = income(fx, "1000000", LocalDate.of(2026, 10, 20), null);                                  // Nov 2026
        IncomeResponse manual = income(fx, "2000000", LocalDate.of(2026, 10, 20), FinancialPeriodChoice.explicit(2026, 12)); // Dec 2026
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).containsExactly(auto.id());
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).containsExactly(manual.id());
        // back to AUTO applies the rule again
        assign(fx, manual.id(), FinancialPeriodChoice.AUTO);
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(auto.id(), manual.id());
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).isEmpty();

        // editing the date of an AUTO income moves its period with the rule (Oct -> Nov reception = Nov -> Dec label)
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse edited = updateIncomePort.updateIncome(new UpdateIncomeCommand(fx.accountId(), auto.id(), null, fx.catIncome(), "Editado", cop("1000000"), LocalDate.of(2026, 11, 3), null, null));
        assertThat(edited.financialPeriod().source()).isEqualTo("AUTO");
        assertThat(edited.financialPeriod().month()).isEqualTo(12);
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).containsExactly(auto.id());
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).containsExactly(manual.id());

        // a duplicate never inherits the assignment and follows the rule of its own date
        assign(fx, manual.id(), FinancialPeriodChoice.explicit(2027, 3));
        RequestIdempotencyContext.set(uniqueKey());
        IncomeResponse copy = duplicateIncomePort.duplicateIncome(new DuplicateIncomeCommand(fx.accountId(), manual.id(), LocalDate.of(2026, 12, 31), null, null));
        assertThat(copy.financialPeriod().source()).isEqualTo("AUTO");
        assertThat(copy.financialPeriod().year()).isEqualTo(2027);
        assertThat(copy.financialPeriod().month()).isEqualTo(1);

        // bulk assignment and bulk back to AUTO
        currentUser.set(fx.partA());
        // cancelled incomes never add up
        cancelIncomePort.cancelIncome(fx.accountId(), copy.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).doesNotContain(copy.id());
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo("0");

        // imported: no period -> AUTO by the rule; explicit pair prevails
        byte[] file = workbook(fx, new String[]{"2026-10-31", "Importado auto", "%CAT%", "800000", "", "", "", ""}, new String[]{"2026-10-31", "Importado manual", "%CAT%", "900000", "", "", "2027", "2"});
        ImportBatchView preview = importBatchPort.preview(new ImportBatchPort.PreviewCommand(fx.accountId(), ImportType.INCOMES, "ingresos.xlsx", file.length, file));
        importBatchPort.confirm(new ImportBatchPort.ConfirmCommand(fx.accountId(), ImportType.INCOMES, preview.batchId(), false, false, "it-key-" + preview.batchId()));
        long importedAuto = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND description = 'Importado auto'", Long.class, fx.accountId());
        long importedManual = jdbc.queryForObject("SELECT id FROM incomes WHERE account_id = ? AND description = 'Importado manual'", Long.class, fx.accountId());
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).contains(importedAuto).doesNotContain(importedManual);
        assertThat(list(fx, 2027, 2, IncomeBasis.ASSIGNED)).containsExactly(importedManual);
    }

    @Test
    void bulkAssignmentMovesAndRestoresIncomesWithTheRule() {
        Fx fx = cycleFixture();
        IncomeResponse a = income(fx, "100", LocalDate.of(2026, 10, 1), null);
        IncomeResponse b = income(fx, "200", LocalDate.of(2026, 10, 31), null);
        var moved = assignBulk(fx, List.of(a.id(), b.id()), FinancialPeriodChoice.explicit(2027, 5));
        assertThat(moved.byPeriod()).hasSize(1);
        assertThat(list(fx, 2027, 5, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(a.id(), b.id());
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).isEmpty();
        var back = assignBulk(fx, List.of(a.id(), b.id()), FinancialPeriodChoice.AUTO);
        assertThat(back.byPeriod()).extracting(p -> p.month()).containsExactly(11);
        assertThat(list(fx, 2026, 11, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(a.id(), b.id());
    }

    @Autowired com.easyfinance.income.application.port.in.AssignIncomePeriodPort bulkPort;

    private com.easyfinance.income.application.response.IncomePeriodAssignmentResponse assignBulk(Fx fx, List<Long> ids, FinancialPeriodChoice choice) {
        currentUser.set(fx.partA());
        RequestIdempotencyContext.set(uniqueKey());
        return bulkPort.assignPeriods(new AssignIncomePeriodsCommand(fx.accountId(), ids, choice));
    }

    // ------------------------------------------------------------------------------------------ 5) move A -> B and back

    @Test
    void movingAnIncomeBetweenPeriodsAppearsOnceInTheTargetAndLeavesMoneyUntouched() {
        Fx fx = cycleFixture();
        IncomeResponse a = income(fx, "2500000.50", LocalDate.of(2026, 11, 14), null); // automatic: Dec 2026
        income(fx, "100000", LocalDate.of(2026, 11, 20), null);                          // automatic: Dec 2026 too
        String frozenBefore = frozen(fx, a.id());
        String detailBefore = jdbc.queryForObject("SELECT category_id || '|' || participant_id FROM incomes WHERE id = ?", String.class, a.id());
        String liquidityBefore = liquiditySignature(fx);
        BigDecimal totalBefore = jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ?", BigDecimal.class, fx.accountId());
        long auditBefore = count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'");

        assign(fx, a.id(), FinancialPeriodChoice.explicit(2027, 1));
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).doesNotContain(a.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).containsOnlyOnce(a.id());
        assertThat(monthlyAssigned(fx, 2026, 12)).isEqualByComparingTo("100000");
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo("2500000.50");
        assertThat(categoryAssigned(fx, "2026-11-15", "2026-12-14")).isEqualByComparingTo("100000");
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("2500000.50");
        assertThat(frozen(fx, a.id())).isEqualTo(frozenBefore);
        assertThat(jdbc.queryForObject("SELECT category_id || '|' || participant_id FROM incomes WHERE id = ?", String.class, a.id())).isEqualTo(detailBefore);
        assertThat(liquiditySignature(fx)).isEqualTo(liquidityBefore);
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM incomes WHERE account_id = ?", BigDecimal.class, fx.accountId())).isEqualByComparingTo(totalBefore);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_ASSIGNED'")).isEqualTo(auditBefore + 1);

        assign(fx, a.id(), FinancialPeriodChoice.AUTO);
        assertThat(list(fx, 2026, 12, IncomeBasis.ASSIGNED)).containsOnlyOnce(a.id());
        assertThat(list(fx, 2027, 1, IncomeBasis.ASSIGNED)).doesNotContain(a.id());
        assertThat(monthlyAssigned(fx, 2026, 12)).isEqualByComparingTo("2600000.50");
        assertThat(frozen(fx, a.id())).isEqualTo(frozenBefore);
        assertThat(liquiditySignature(fx)).isEqualTo(liquidityBefore);
        assertThat(count("audit_events WHERE account_id = " + fx.accountId() + " AND event_type = 'INCOME_PERIOD_CLEARED'")).isEqualTo(1);
        assertThat(count("incomes WHERE account_id = " + fx.accountId())).isEqualTo(2);
    }

    // ------------------------------------------------------------------------------------------ 6) monthly / annual filters and partial ranges

    @Test
    void financialYearFilterRunsFromJanuaryToDecemberLabelsAndPartialRangesAreCoherent() {
        Fx fx = cycleFixture();
        IncomeResponse nov30y25 = income(fx, "1000000", LocalDate.of(2025, 11, 30), null);  // Dec 2025
        IncomeResponse dec01y25 = income(fx, "2000000", LocalDate.of(2025, 12, 1), null);   // Jan 2026
        IncomeResponse nov30y26 = income(fx, "3000000", LocalDate.of(2026, 11, 30), null);  // Dec 2026
        IncomeResponse dec01y26 = income(fx, "4000000", LocalDate.of(2026, 12, 1), null);   // Jan 2027
        IncomeResponse dec31y26 = income(fx, "5000000", LocalDate.of(2026, 12, 31), null);  // Jan 2027
        IncomeResponse manual = income(fx, "6000000", LocalDate.of(2026, 12, 20), FinancialPeriodChoice.explicit(2027, 12)); // Dec 2027

        assertThat(list(fx, 2027, null, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(dec01y26.id(), dec31y26.id(), manual.id());
        assertThat(list(fx, 2026, null, IncomeBasis.ASSIGNED)).containsExactlyInAnyOrder(dec01y25.id(), nov30y26.id());
        assertThat(list(fx, 2025, null, IncomeBasis.ASSIGNED)).containsExactly(nov30y25.id());
        List<Long> all = new ArrayList<>();
        for (int y : new int[]{2025, 2026, 2027}) all.addAll(list(fx, y, null, IncomeBasis.ASSIGNED));
        assertThat(all).hasSize(6).doesNotHaveDuplicates();
        // annual category query: start of January's period to end of December's period
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-12-14")).isEqualByComparingTo("15000000");
        // partial ranges: windows are by start. A range holding 15/12 takes the whole January 2027 (both automatic incomes), one from 20/12 takes none
        assertThat(categoryAssigned(fx, "2026-12-15", "2026-12-31")).isEqualByComparingTo("9000000");
        assertThat(categoryAssigned(fx, "2026-12-20", "2026-12-31")).isEqualByComparingTo("0");
        assertThat(bridgeAssigned(fx, "2026-12-20", "2026-12-31")).isEqualByComparingTo("0");
        // monthly = category = list for the same period
        assertThat(monthlyAssigned(fx, 2027, 1)).isEqualByComparingTo("9000000");
        assertThat(listedTotal(fx, 2027, 1)).isEqualByComparingTo("9000000");
        assertThat(categoryAssigned(fx, "2026-12-15", "2027-01-14")).isEqualByComparingTo("9000000");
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
