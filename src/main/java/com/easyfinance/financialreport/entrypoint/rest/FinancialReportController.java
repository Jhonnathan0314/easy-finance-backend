package com.easyfinance.financialreport.entrypoint.rest;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.financialreport.application.port.in.FinancialReportQueryPort;
import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;
import com.easyfinance.financialreport.application.service.FinancialReportExportAuditService;
import com.easyfinance.financialreport.application.service.FinancialReportExportService;
import com.easyfinance.shared.application.CurrentUserProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/reports")
@Tag(name = "Financial reports (EF-19)")
public class FinancialReportController {
    private final FinancialReportQueryPort query;
    private final FinancialReportExportService exports;
    private final FinancialReportExportAuditService audit;
    private final AccountAuthorizationService authorization;
    private final CurrentUserProvider currentUser;

    public FinancialReportController(FinancialReportQueryPort query, FinancialReportExportService exports,
                                     FinancialReportExportAuditService audit, AccountAuthorizationService authorization,
                                     CurrentUserProvider currentUser) {
        this.query = query; this.exports = exports; this.audit = audit; this.authorization = authorization; this.currentUser = currentUser;
    }

    @GetMapping("/financial")
    @Operation(summary = "Consulta financiera consolidada EF-19; lectura de miembro activo", description = "Contrato EF-19/v1. Las cifras confirmadas y las proyecciones EF-17 permanecen separadas; los filtros no aplicables se informan en filters.notApplicableSections.")
    @ApiResponse(responseCode = "200", description = "Informe consolidado", content = @Content(schema = @Schema(implementation = FinancialReportView.class)))
    @ApiResponse(responseCode = "400", description = "Rango, ciclo o filtro inválido")
    @ApiResponse(responseCode = "403", description = "La cuenta no pertenece al miembro autenticado")
    public FinancialReportView financial(@PathVariable Long accountId, @RequestParam LocalDate from, @RequestParam LocalDate to,
                                         @RequestParam(required = false) LocalDate asOf, @RequestParam(required = false) com.easyfinance.periods.domain.PeriodType periodType,
                                         @RequestParam(required = false) Integer cycleStartDay, @RequestParam(required = false) Long participantId,
                                         @RequestParam(required = false) Long categoryId, @RequestParam(required = false) String categoryScope,
                                         @RequestParam(required = false) String sections, @RequestParam(defaultValue = "false") boolean includeForecast,
                                         @RequestParam(required = false) String forecastScenario, @RequestParam(required = false) Integer forecastHorizon) {
        return query.query(new FinancialReportQuery(accountId, from, to, asOf, periodType, cycleStartDay, participantId, categoryId, categoryScope,
                split(sections), includeForecast, forecastScenario, forecastHorizon, periodType, cycleStartDay));
    }

    @GetMapping("/financial.xlsx")
    @Operation(summary = "Exportación financiera consolidada EF-19; solo administrador", description = "El XLSX se construye desde el mismo FinancialReportView y registra auditoría fuera de la transacción de lectura.")
    @ApiResponse(responseCode = "200", description = "XLSX multihoja")
    @ApiResponse(responseCode = "403", description = "Se requiere administrador de cuenta")
    public ResponseEntity<ByteArrayResource> export(@PathVariable Long accountId, @RequestParam LocalDate from, @RequestParam LocalDate to,
                                                    @RequestParam(required = false) LocalDate asOf, @RequestParam(required = false) com.easyfinance.periods.domain.PeriodType periodType,
                                                    @RequestParam(required = false) Integer cycleStartDay, @RequestParam(required = false) Long participantId,
                                                    @RequestParam(required = false) Long categoryId, @RequestParam(required = false) String categoryScope,
                                                    @RequestParam(required = false) String sections, @RequestParam(defaultValue = "false") boolean includeForecast,
                                                    @RequestParam(required = false) String forecastScenario, @RequestParam(required = false) Integer forecastHorizon) {
        authorization.requireActiveAdminForActiveAccount(accountId, currentUser.currentUser().orElseThrow().participantId());
        var request = new FinancialReportQuery(accountId, from, to, asOf, periodType, cycleStartDay, participantId, categoryId, categoryScope,
                split(sections), includeForecast, forecastScenario, forecastHorizon, periodType, cycleStartDay);
        var file = exports.export(request);
        audit.record(accountId, "XLSX", file.view().metadata().contractVersion());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.filename()).build().toString()).contentLength(file.content().length).body(new ByteArrayResource(file.content()));
    }
    private List<String> split(String value) { return value == null || value.isBlank() ? List.of() : Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList(); }
}
