package com.easyfinance.liquidity.entrypoint.rest;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Queries;
import com.easyfinance.liquidity.application.response.LiquidityViews.DataQualityView;
import com.easyfinance.liquidity.application.response.LiquidityViews.LiquidityView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "Liquidity (EF-08)", description = """
        Liquidez familiar/individual (efectivo, bancos, billeteras), pasivo de tarjetas aparte y calidad de datos. Solo lectura, cualquier miembro activo. \
        asOf (<= hoy) o un periodo (periodType, year, month; saldo al fin del periodo, recortado a hoy). Los movimientos sin cuenta asignada nunca se imputan (unassigned, dataWarnings UNASSIGNED_MOVEMENTS); \
        completeness es COMPLETE solo si no hay limitaciones; si no PARTIAL con limitations[] (ACCOUNT_NOT_INITIALIZED, COVERAGE_BEFORE_OPENING, UNASSIGNED_MOVEMENTS, UNDATED_FINANCING_MOVEMENTS, UNRESOLVED_CASH_REFERENCE). Prestamos recibidos, dinero prestado y cobros (EF-09) estan integrados. Errores: ASOF_IN_FUTURE, ASOF_AND_PERIOD_EXCLUSIVE, LIQUIDITY_VIEW_INVALID, LIQUIDITY_PARTICIPANT_INVALID.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/liquidity")
public class LiquidityController {

    private final Queries queries;

    public LiquidityController(Queries queries) {
        this.queries = queries;
    }

    @GetMapping
    @Operation(summary = "Liquidez, pasivo de tarjetas y posicion financiera neta a una fecha o fin de periodo")
    public LiquidityView liquidity(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                                   @RequestParam(required = false) String view, @RequestParam(required = false) Long participantId, @RequestParam(required = false) String periodType,
                                   @RequestParam(required = false) Integer year, @RequestParam(required = false) Integer month, @RequestParam(required = false) Integer cycleStartDay) {
        return queries.liquidity(accountId, asOf, view, participantId, periodType, year, month, cycleStartDay);
    }

    @GetMapping("/data-quality")
    @Operation(summary = "Calidad de datos: movimientos sin cuenta, medios sin vincular, ingresos sin destino y posibles retiros registrados como gasto")
    public DataQualityView dataQuality(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return queries.dataQuality(accountId, asOf);
    }
}
