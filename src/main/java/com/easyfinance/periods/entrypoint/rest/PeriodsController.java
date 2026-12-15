package com.easyfinance.periods.entrypoint.rest;

import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.command.PeriodCommands.ListPeriods;
import com.easyfinance.periods.application.command.PeriodCommands.ResolvePeriod;
import com.easyfinance.periods.application.command.PeriodCommands.SetPeriodConfig;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodQueryPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.periods.application.response.PeriodResponses.UniformPreviewView;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodConfigView;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodView;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.entrypoint.rest.dto.SetPeriodConfigRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@Tag(name = "Financial periods (EF-07)", description = """
        Ciclos financieros configurables por cuenta. Etiqueta (year, month) = MES DE CIERRE; inicio inclusivo (el dia de inicio abre el ciclo, el dia anterior lo cierra); \
        fin(L) = inicio(L+1) - 1; dia de inicio 1..28 (1 = mes calendario). Tipos: CALENDAR_MONTH (por defecto en los endpoints historicos), FINANCIAL_CYCLE (configuracion \
        operativa de la cuenta: vigencias y transiciones) y RETROSPECTIVE_CYCLE (solo lectura, 'cycleStartDay' uniforme obligatorio; 'cycleStartDay' no se admite con otros tipos).
        En /periods/resolve y /periods el tipo por defecto es FINANCIAL_CYCLE; 'periodType' de la respuesta es el tipo de ESE periodo (sin ciclos configurados un FINANCIAL_CYCLE resuelve meses calendario y responde CALENDAR_MONTH).
        Auth: Bearer JWT. GET = miembro ACTIVO; PUT = ADMIN de una cuenta ACTIVA. Otra cuenta/no miembro -> 404 ACCOUNT_NOT_FOUND; MEMBER en PUT -> 403 ACCOUNT_ADMIN_REQUIRED.
        PUT /period-config: la vigencia solo puede empezar en una etiqueta ESTRICTAMENTE posterior a la etiqueta operativa del dia de negocio (America/Bogota) y su primer ciclo debe abrir despues de hoy, \
        si no -> 422 PERIOD_CONFIG_EFFECTIVE_IN_PAST; cycleStartDay fuera de 1..28 -> 422 PERIOD_CONFIG_INVALID_DAY. Reemplaza la vigencia pendiente (como maximo una); mismo contenido -> 200 sin cambios. \
        NUNCA modifica presupuestos ni fechas de transacciones. Si la cuenta ya aplico una adaptacion COR-04B de presupuestos y la nueva configuracion resolveria otro tipo/rango para alguno de los presupuestos adaptados (reemplazar o revertir la vigencia pendiente, o una vigencia que alcance una etiqueta adaptada) -> 422 PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS; el mismo contenido sigue siendo 200. Otros errores: 422 PERIOD_QUERY_INVALID, PERIOD_CYCLE_START_DAY_REQUIRED, PERIOD_CYCLE_START_DAY_NOT_ALLOWED. Errores: {code,message}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class PeriodsController {

    private final PeriodConfigPort config;
    private final PeriodQueryPort periods;
    private final UniformCyclePort uniform;

    public PeriodsController(PeriodConfigPort config, PeriodQueryPort periods, UniformCyclePort uniform) {
        this.config = config;
        this.periods = periods;
        this.uniform = uniform;
    }

    @GetMapping("/period-config")
    @Operation(summary = "Consultar configuracion de ciclo financiero, ciclo vigente y vigencia pendiente")
    public PeriodConfigView getConfig(@PathVariable Long accountId) {
        return config.get(accountId);
    }

    @GetMapping("/period-config/preview")
    @Operation(summary = "Vista previa SOLO LECTURA del dia de inicio uniforme: presupuestos e impactos que cambian, ejecucion antes/despues, previewHash (ADMIN)")
    public UniformPreviewView previewUniform(@PathVariable Long accountId, @RequestParam Integer day) {
        return uniform.preview(accountId, day);
    }

    @PutMapping("/period-config")
    @Operation(summary = "Aplicar el dia de inicio UNIFORME de todo el historico (ADMIN; Idempotency-Key obligatoria; previewHash de la vista previa)")
    public PeriodConfigView setConfig(@PathVariable Long accountId, @Valid @RequestBody SetPeriodConfigRequest request) {
        if (request.effectiveYear() != null || request.effectiveMonth() != null) {
            return config.set(new SetPeriodConfig(accountId, request.cycleStartDay(), request.effectiveYear(), request.effectiveMonth()));
        }
        return uniform.apply(new ApplyUniformCycle(accountId, request.cycleStartDay(), request.previewHash()));
    }

    @GetMapping("/periods/resolve")
    @Operation(summary = "Resolver etiqueta a rango (year+month) o fecha a etiqueta (date)")
    public PeriodView resolve(@PathVariable Long accountId,
                              @RequestParam(required = false) Integer year,
                              @RequestParam(required = false) Integer month,
                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                              @RequestParam(required = false) PeriodType periodType,
                              @RequestParam(required = false) Integer cycleStartDay) {
        return periods.resolve(new ResolvePeriod(accountId, year, month, date, periodType, cycleStartDay));
    }

    @GetMapping("/periods")
    @Operation(summary = "Listar los ultimos periodos cerrados (por defecto 12, terminando en el ultimo cerrado)")
    public List<PeriodView> list(@PathVariable Long accountId,
                                 @RequestParam(required = false) Integer count,
                                 @RequestParam(required = false) PeriodType periodType,
                                 @RequestParam(required = false) Integer cycleStartDay,
                                 @RequestParam(required = false) Integer endYear,
                                 @RequestParam(required = false) Integer endMonth) {
        return periods.list(new ListPeriods(accountId, count, periodType, cycleStartDay, endYear, endMonth));
    }
}
