package com.easyfinance.financialreport;

import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;
import com.easyfinance.financialreport.application.service.FinancialReportExportService;
import com.easyfinance.financialreport.application.service.FinancialReportExportAuditService;
import com.easyfinance.financialreport.application.usecase.FinancialReportQueryUseCase;
import com.easyfinance.periods.PeriodsITSupport;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** EF-19: one PostgreSQL snapshot must produce equal JSON/XLSX figures and preserve UNKNOWN. */
class FinancialReportIT extends PeriodsITSupport {
    @Autowired FinancialReportQueryUseCase reports;
    @Autowired FinancialReportExportService exports;
    @Autowired FinancialReportExportAuditService exportAudit;
    @Autowired JdbcTemplate jdbc;

    @Test
    void jsonAndXlsxUseTheSameSnapshotAndKeepUnknownValues() throws Exception {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long expenseCategory = category(fx.accountId(), "EXPENSE");
        long incomeCategory = category(fx.accountId(), "INCOME");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), expenseCategory, paymentMethod, fx.admin(), 75, "2026-12-05");
        income(fx.accountId(), incomeCategory, fx.admin(), 120, "2026-12-06");
        var request = new FinancialReportQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), null,
                null, null, null, null, null, List.of("ECONOMIC", "POSITION", "CATEGORIES"), false, null, null, null, null);

        FinancialReportView json = reports.query(request);
        var filtered = reports.query(new FinancialReportQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), null,
                null, null, fx.admin(), expenseCategory, "LEAF", List.of("CATEGORIES"), false, null, null, null, null));
        assertThat(filtered.sections().get("CATEGORIES").rows()).allSatisfy(row -> assertThat(row.get("categoryId")).isEqualTo(expenseCategory));
        assertThat(filtered.sections().get("CATEGORIES").rows()).anySatisfy(row -> assertThat(row.get("amount")).isEqualTo(new java.math.BigDecimal("75.00")));
        var file = exports.export(request);
        exportAudit.record(fx.accountId(), "XLSX", json.metadata().contractVersion());
        assertThat(json.metadata().snapshotIsolation()).isEqualTo("REPEATABLE_READ");
        assertThat(json.position().totalNetWorth()).isNull();

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            var economic = workbook.getSheet("Economico");
            String consumption = valueFor(economic, "total.consumption.total");
            assertThat(new java.math.BigDecimal(consumption)).isEqualByComparingTo(json.economic().total().consumption().total());
            assertThat(valueFor(workbook.getSheet("Posicion"), "totalNetWorth")).isEqualTo("UNKNOWN");
            assertThat(workbook.getSheet("CATEGORIES")).isNotNull();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE account_id=? AND event_type='FINANCIAL_REPORT_EXPORTED'", Integer.class, fx.accountId())).isEqualTo(1);
    }

    @Test
    void exportRequiresAnAccountAdministrator() {
        Fx fx = fixture();
        currentUser.as(fx.member());
        var request = new FinancialReportQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 13), null,
                null, null, null, null, null, List.of("ECONOMIC"), false, null, null, null, null);
        assertThatThrownBy(() -> exports.export(request)).hasMessageContaining("admin");
    }

    @Test
    void budgetsUseEf07RangeAndEffectiveEf16Execution() {
        Fx fx = fixture();
        currentUser.as(fx.admin());
        long category = category(fx.accountId(), "EXPENSE");
        long paymentMethod = paymentMethod(fx.accountId());
        expense(fx.accountId(), category, paymentMethod, fx.admin(), 40, "2026-11-05");
        expense(fx.accountId(), category, paymentMethod, fx.admin(), 7, "2026-12-05");
        long november = jdbc.queryForObject("INSERT INTO budgets(account_id,year,month,name,status,period_type,period_start,period_end) VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), 2026, 11, "EF19 November budget", "ACTIVE", "CALENDAR_MONTH", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        long december = jdbc.queryForObject("INSERT INTO budgets(account_id,year,month,name,status,period_type,period_start,period_end) VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                fx.accountId(), 2026, 12, "EF19 December budget", "ACTIVE", "CALENDAR_MONTH", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        jdbc.update("INSERT INTO sub_budgets(account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type,participant_id,category_scope) VALUES(?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), november, category, "EF19 November line", new java.math.BigDecimal("100"), java.math.BigDecimal.ZERO, "ACTIVE", "MANUAL", fx.admin(), "EXACT");
        jdbc.update("INSERT INTO sub_budgets(account_id,budget_id,category_id,name,planned_amount,spent_amount,status,source_type,participant_id,category_scope) VALUES(?,?,?,?,?,?,?,?,?,?)",
                fx.accountId(), december, category, "EF19 December line", new java.math.BigDecimal("80"), java.math.BigDecimal.ZERO, "ACTIVE", "MANUAL", fx.admin(), "EXACT");

        var report = reports.query(new FinancialReportQuery(fx.accountId(), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 10), null,
                null, null, fx.admin(), category, "LEAF", List.of("BUDGETS"), false, null, null, null, null));
        var section = report.sections().get("BUDGETS");
        assertThat(section.totals().get("plannedAmount")).isEqualTo(new java.math.BigDecimal("180.00"));
        assertThat(section.totals().get("executedAmount")).isEqualTo(new java.math.BigDecimal("47.00"));
        assertThat(section.totals().get("pendingAmount")).isEqualTo(new java.math.BigDecimal("133.00"));
        assertThat(section.rows()).hasSize(2).anySatisfy(row -> {
            assertThat(((java.sql.Date) row.get("period_start")).toLocalDate()).isEqualTo(LocalDate.of(2026, 11, 1));
            assertThat(row.get("executed_amount")).isEqualTo(new java.math.BigDecimal("40.00"));
            assertThat(row.get("pending_amount")).isEqualTo(new java.math.BigDecimal("60.00"));
        }).anySatisfy(row -> {
            assertThat(((java.sql.Date) row.get("period_start")).toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 1));
            assertThat(row.get("executed_amount")).isEqualTo(new java.math.BigDecimal("7.00"));
            assertThat(row.get("pending_amount")).isEqualTo(new java.math.BigDecimal("73.00"));
        });
    }

    private String valueFor(org.apache.poi.ss.usermodel.Sheet sheet, String key) {
        for (int row = 1; row <= sheet.getLastRowNum(); row++) {
            var current = sheet.getRow(row);
            if (current != null && key.equals(current.getCell(0).getStringCellValue())) {
                var value = current.getCell(1);
                return value.getCellType() == org.apache.poi.ss.usermodel.CellType.NUMERIC ? Double.toString(value.getNumericCellValue()) : value.getStringCellValue();
            }
        }
        return null;
    }
}
