package com.easyfinance.financialreport.application.service;

import com.easyfinance.financialreport.application.port.in.FinancialReportQueryPort;
import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.shared.application.CurrentUserProvider;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.LinkedHashMap;

/** Builds XLSX from the same immutable view returned by JSON. */
@Service
public class FinancialReportExportService {
    private final FinancialReportQueryPort query;
    private final AccountAuthorizationService authorization;
    private final CurrentUserProvider currentUser;
    public FinancialReportExportService(FinancialReportQueryPort query, AccountAuthorizationService authorization, CurrentUserProvider currentUser) {
        this.query = query; this.authorization = authorization; this.currentUser = currentUser;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Exported export(FinancialReportQuery request) {
        authorization.requireActiveAdminForActiveAccount(request.accountId(), currentUser.currentUser().orElseThrow().participantId());
        FinancialReportView view = query.query(request);
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(workbook, "Resumen", ordered("completeness", view.completeness(), "contractVersion", view.metadata().contractVersion()));
            sheet(workbook, "FlujoCaja", ordered("economic", view.economic().total().cash(), "consumption", view.economic().total().consumption().total()));
            sheet(workbook, "Posicion", ordered("financialNetPosition", view.position().financialNetPosition(), "totalNetWorth", view.position().totalNetWorth()));
            for (var entry : view.sections().entrySet()) {
                var s = workbook.createSheet(safe(entry.getKey()));
                Row h = s.createRow(0); h.createCell(0).setCellValue("status"); h.createCell(1).setCellValue(entry.getValue().status());
                int row = 1;
                for (Map<String,Object> item : entry.getValue().rows()) {
                    Row r = s.createRow(row++); int col = 0;
                    for (var cell : item.entrySet()) { r.createCell(col++).setCellValue(cell.getValue() == null ? "" : String.valueOf(cell.getValue())); }
                }
            }
            var warnings = workbook.createSheet("Advertencias");
            warnings.createRow(0).createCell(0).setCellValue("code");
            int row = 1; for (var w : view.warnings()) warnings.createRow(row++).createCell(0).setCellValue(w.code() + ": " + w.message());
            workbook.write(out);
            return new Exported("easy-finance-financial-report.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray(), view);
        } catch (Exception ex) { throw new IllegalStateException("Could not generate financial report export", ex); }
    }
    private void sheet(Workbook workbook, String name, Map<String,Object> values) {
        var s = workbook.createSheet(name); int row = 0;
        for (var value : values.entrySet()) { Row r = s.createRow(row++); r.createCell(0).setCellValue(value.getKey()); r.createCell(1).setCellValue(value.getValue() == null ? "" : String.valueOf(value.getValue())); }
    }
    private Map<String,Object> ordered(String k1, Object v1, String k2, Object v2) {
        Map<String,Object> values = new LinkedHashMap<>(); values.put(k1, v1); values.put(k2, v2); return values;
    }
    private String safe(String name) { return name.length() > 31 ? name.substring(0, 31) : name; }
    public record Exported(String filename, String contentType, byte[] content, FinancialReportView view) {}
}
