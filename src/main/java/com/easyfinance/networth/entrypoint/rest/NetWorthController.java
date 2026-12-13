package com.easyfinance.networth.entrypoint.rest;

import com.easyfinance.networth.application.response.NetWorthViews.NetWorthChangesView;
import com.easyfinance.networth.application.response.NetWorthViews.NetWorthView;
import com.easyfinance.networth.application.usecase.NetWorthUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "Net worth (EF-12)", description = """
        Patrimonio TOTAL = posicion financiera (EF-09) + activos no financieros valorados por declaracion. Solo lectura, cualquier miembro activo. Compone lectores existentes: no almacena nada ni crea lineas de ajuste. \
        totalNetWorth es null si la liquidez no es computable (usar netWorthExcludingLiquidity). Los activos sin valoracion NO se reconocen (nunca valen cero). \
        Errores: ASOF_IN_FUTURE, FLOWS_RANGE_INVALID, TO_IN_FUTURE, FLOWS_RANGE_TOO_LARGE.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/analytics/net-worth")
public class NetWorthController {

    private final NetWorthUseCase useCase;

    public NetWorthController(NetWorthUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping
    @Operation(summary = "Patrimonio total a una fecha (financiero + activos)")
    public NetWorthView netWorth(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return useCase.netWorth(accountId, asOf);
    }

    @GetMapping("/changes")
    @Operation(summary = "Variacion del patrimonio total de un rango, descompuesta (flujos financieros + valoracion de activos)")
    public NetWorthChangesView changes(@PathVariable Long accountId, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return useCase.changes(accountId, from, to);
    }
}
