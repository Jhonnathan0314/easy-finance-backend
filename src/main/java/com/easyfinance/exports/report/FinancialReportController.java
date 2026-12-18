package com.easyfinance.exports.report;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;

/**
 * Informe financiero general (xlsx de solo consulta). El libro se construye ANTES de escribir la respuesta, de modo que cualquier error (permisos,
 * fechas inválidas, límite de concurrencia) sale como la estructura de error normal de la API y nunca como un archivo a medias.
 */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/exports")
public class FinancialReportController {

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final FinancialReportService service;

    public FinancialReportController(FinancialReportService service) {
        this.service = service;
    }

    @Operation(summary = "Informe financiero general en Excel (solo consulta, no reimportable)")
    @GetMapping("/financial-report")
    public void financialReport(@PathVariable Long accountId,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                HttpServletResponse response) throws IOException {
        try (ReportHandle report = service.generate(accountId, from, to)) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(XLSX);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(report.filename()).build().toString());
            response.setHeader("Cache-Control", "no-store");
            report.writeTo(response.getOutputStream());
        }
    }
}
