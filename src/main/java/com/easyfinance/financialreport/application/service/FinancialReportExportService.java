package com.easyfinance.financialreport.application.service;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.financialreport.application.port.in.FinancialReportQueryPort;
import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.io.ByteArrayOutputStream;
import java.util.*;

/** XLSX is a typed projection of exactly the same FinancialReportView returned by JSON. */
@Service
public class FinancialReportExportService {
    private final FinancialReportQueryPort query;
    private final AccountAuthorizationService authorization;
    private final CurrentUserProvider currentUser;
    private final ObjectMapper mapper;

    public FinancialReportExportService(FinancialReportQueryPort query, AccountAuthorizationService authorization,
                                        CurrentUserProvider currentUser, ObjectMapper mapper) {
        this.query = query; this.authorization = authorization; this.currentUser = currentUser; this.mapper = mapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Exported export(FinancialReportQuery request) {
        authorization.requireActiveAdminForActiveAccount(request.accountId(), currentUser.currentUser().orElseThrow().participantId());
        FinancialReportView view = query.query(request);
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            keyValueSheet(workbook, "Metadatos", mapper.valueToTree(view.metadata()));
            keyValueSheet(workbook, "Filtros", mapper.valueToTree(view.filters()));
            keyValueSheet(workbook, "Resumen", mapper.valueToTree(summary(view)));
            objectSheet(workbook, "Economico", view.economic());
            objectSheet(workbook, "Posicion", view.position());
            for (var entry : view.sections().entrySet()) sectionSheet(workbook, entry.getKey(), entry.getValue());
            if (view.forecast() != null) objectSheet(workbook, "Proyeccion", view.forecast());
            warningsSheet(workbook, view.warnings());
            workbook.write(out);
            return new Exported("easy-finance-financial-report.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray(), view);
        } catch (Exception ex) { throw new IllegalStateException("Could not generate financial report export", ex); }
    }

    private Map<String,Object> summary(FinancialReportView view) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("completeness", view.completeness()); result.put("contractVersion", view.metadata().contractVersion());
        result.put("snapshotIsolation", view.metadata().snapshotIsolation()); result.put("requestedSections", view.filters().requestedSections());
        result.put("notApplicableSections", view.filters().notApplicableSections());
        for (var entry : view.sections().entrySet()) result.put("section." + entry.getKey() + ".status", entry.getValue().status());
        return result;
    }

    private void keyValueSheet(Workbook workbook, String name, JsonNode node) {
        var sheet = workbook.createSheet(name); writeHeader(sheet, "campo", "valor");
        List<Map.Entry<String,JsonNode>> values = new ArrayList<>(); flatten(node, "", values);
        int row = 1; for (var value : values) { Row r = sheet.createRow(row++); r.createCell(0).setCellValue(value.getKey()); put(r.createCell(1), value.getValue()); }
        sheet.createFreezePane(0, 1); sheet.autoSizeColumn(0); sheet.autoSizeColumn(1);
    }

    private void objectSheet(Workbook workbook, String name, Object value) { keyValueSheet(workbook, name, mapper.valueToTree(value)); }

    private void sectionSheet(Workbook workbook, String name, FinancialReportView.Section section) {
        var sheet = workbook.createSheet(safe(name)); writeHeader(sheet, "status", "reason");
        Row state = sheet.createRow(1); state.createCell(0).setCellValue(section.status()); state.createCell(1).setCellValue(section.reason() == null ? "" : section.reason());
        int row = 3; sheet.createRow(2).createCell(0).setCellValue("TOTALES");
        for (var entry : section.totals().entrySet()) { Row r = sheet.createRow(row++); r.createCell(0).setCellValue(entry.getKey()); put(r.createCell(1), mapper.valueToTree(entry.getValue())); }
        row++;
        if (!section.rows().isEmpty()) {
            LinkedHashSet<String> headers = new LinkedHashSet<>(); section.rows().forEach(item -> headers.addAll(item.keySet()));
            Row header = sheet.createRow(row++); int c = 0; for (String h : headers) header.createCell(c++).setCellValue(h);
            for (Map<String,Object> item : section.rows()) { Row data = sheet.createRow(row++); c = 0; for (String h : headers) put(data.createCell(c++), mapper.valueToTree(item.get(h))); }
        }
        sheet.createFreezePane(0, 1); for (int i = 0; i < Math.max(2, section.rows().stream().mapToInt(Map::size).max().orElse(2)); i++) sheet.autoSizeColumn(i);
    }

    private void warningsSheet(Workbook workbook, List<FinancialReportView.Warning> warnings) {
        var sheet = workbook.createSheet("Advertencias"); writeHeader(sheet, "code", "message", "details");
        int row = 1; for (var warning : warnings) { Row r = sheet.createRow(row++); r.createCell(0).setCellValue(warning.code()); r.createCell(1).setCellValue(warning.message()); r.createCell(2).setCellValue(mapper.valueToTree(warning.details()).toString()); }
        sheet.createFreezePane(0, 1); sheet.autoSizeColumn(0); sheet.autoSizeColumn(1); sheet.autoSizeColumn(2);
    }

    private void flatten(JsonNode node, String prefix, List<Map.Entry<String,JsonNode>> output) {
        if (node == null || node.isNull() || node.isValueNode()) { output.add(Map.entry(prefix.isBlank() ? "value" : prefix, node)); return; }
        if (node.isArray()) { int i = 0; for (JsonNode child : node) flatten(child, prefix + "[" + i++ + "]", output); return; }
        node.fields().forEachRemaining(entry -> flatten(entry.getValue(), prefix.isBlank() ? entry.getKey() : prefix + "." + entry.getKey(), output));
    }

    private void put(org.apache.poi.ss.usermodel.Cell cell, JsonNode value) {
        if (value == null || value.isNull()) { cell.setCellValue("UNKNOWN"); return; }
        if (value.isNumber()) { cell.setCellValue(value.decimalValue().doubleValue()); return; }
        if (value.isBoolean()) { cell.setCellValue(value.booleanValue()); return; }
        if (value.isTextual()) { cell.setCellValue(value.textValue()); return; }
        cell.setCellValue(value.toString());
    }

    private void writeHeader(org.apache.poi.ss.usermodel.Sheet sheet, String... headers) { Row row = sheet.createRow(0); for (int i = 0; i < headers.length; i++) row.createCell(i).setCellValue(headers[i]); }
    private String safe(String name) { return name.length() > 31 ? name.substring(0, 31) : name; }
    public record Exported(String filename, String contentType, byte[] content, FinancialReportView view) {}
}
