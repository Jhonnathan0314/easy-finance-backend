package com.easyfinance.financialflows.entrypoint.rest;

import com.easyfinance.financialflows.application.response.FlowViews.FinancialEventsPage;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialFlowsView;
import com.easyfinance.financialflows.application.response.FlowViews.FinancialPositionView;
import com.easyfinance.financialflows.application.usecase.FinancialFlowsUseCase;
import com.easyfinance.periods.domain.PeriodType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "Financial flows (EF-09)", description = """
        Consumo economico, flujo de caja y variacion del patrimonio FINANCIERO (scope FINANCIAL; totalNetWorth, otherAssets y otherLiabilities son null hasta EF-12). Solo lectura, cualquier miembro activo. \
        El interes retenido (ALREADY_WITHHELD) es informativo: el ingreso registrado ya viene neto y no se resta dos veces. Los flujos de caja solo cuentan eventos con fecha exacta posteriores a la apertura de cada cuenta. \
        completeness COMPLETE|PARTIAL con limitations[]; structuralWarnings NON_FINANCIAL_ASSETS_NOT_INCLUDED_EF12 y CONSUMPTION_MAY_INCLUDE_ASSET_ACQUISITIONS_EF12. \
        Errores: FLOWS_RANGE_INVALID, TO_IN_FUTURE, FLOWS_RANGE_TOO_LARGE, FLOWS_GROUP_BY_INVALID, FLOWS_PARTICIPANT_INVALID, ASOF_IN_FUTURE, PAGINATION_INVALID, ECONOMIC_CLASS_INVALID.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/analytics")
public class FinancialFlowsController {

    private final FinancialFlowsUseCase useCase;

    public FinancialFlowsController(FinancialFlowsUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping("/financial-flows")
    @Operation(summary = "Consumo economico, flujo de caja y variacion del patrimonio financiero de un rango")
    public FinancialFlowsView flows(@PathVariable Long accountId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) String groupBy,
                                    @RequestParam(required = false) PeriodType periodType, @RequestParam(required = false) Integer cycleStartDay, @RequestParam(required = false) Long participantId) {
        return useCase.flows(accountId, from, to, groupBy, periodType, cycleStartDay, participantId);
    }

    @GetMapping("/financial-position")
    @Operation(summary = "Posicion financiera neta (liquidez + por cobrar - deudas - tarjetas) a una fecha")
    public FinancialPositionView position(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return useCase.position(accountId, asOf);
    }

    @GetMapping("/financial-events")
    @Operation(summary = "Eventos financieros clasificados (auditoria de los indicadores)")
    public FinancialEventsPage events(@PathVariable Long accountId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) String economicClass,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return useCase.events(accountId, from, to, economicClass, page, size);
    }
}
