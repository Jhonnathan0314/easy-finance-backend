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
        var request = new FinancialReportQuery(fx.accountId(), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), null,
                null, null, null, null, null, List.of("ECONOMIC", "POSITION", "CATEGORIES"), false, null, null, null, null);

        FinancialReportView json = reports.query(request);
        var file = exports.export(request);
        exportAudit.record(fx.accountId(), "XLSX", json.metadata().contractVersion());
        assertThat(json.metadata().snapshotIsolation()).isEqualTo("REPEATABLE_READ");
        assertThat(json.position().totalNetWorth()).isNull();

        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            var cash = workbook.getSheet("FlujoCaja");
            String consumption = cash.getRow(1).getCell(1).getStringCellValue();
            assertThat(new java.math.BigDecimal(consumption)).isEqualByComparingTo(json.economic().total().consumption().total());
            assertThat(workbook.getSheet("Posicion").getRow(1).getCell(1).getStringCellValue()).isEmpty();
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
}
