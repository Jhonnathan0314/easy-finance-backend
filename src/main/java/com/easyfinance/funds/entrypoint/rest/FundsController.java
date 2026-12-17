package com.easyfinance.funds.entrypoint.rest;

import com.easyfinance.funds.application.response.FundViews.FundAvailabilityView;
import com.easyfinance.funds.application.response.FundViews.FundEligibleTransfersView;
import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.funds.application.response.FundViews.FundRenewalResult;
import com.easyfinance.funds.application.response.FundViews.FundSummaryView;
import com.easyfinance.funds.application.response.FundViews.FundTargetHistoryView;
import com.easyfinance.funds.application.usecase.FundQueryUseCase;
import com.easyfinance.funds.application.usecase.FundUseCase;
import com.easyfinance.funds.application.usecase.FundUseCase.CreateFund;
import com.easyfinance.funds.application.usecase.FundUseCase.RenewFund;
import com.easyfinance.funds.application.usecase.FundUseCase.UpdateFund;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundState;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.CreateFundRequest;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.RenewFundRequest;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.FundStateChangeRequest;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.UpdateFundRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@Tag(name = "Funds (EF-10)", description = """
        Fondos y provisiones: reservas DERIVADAS (el saldo es la suma de sus movimientos activos, nunca un valor guardado). Un fondo no es dinero ni patrimonio nuevo, no crea gastos, ingresos ni transferencias \
        y no cambia consumo, caja ni liquidez (EF-08/EF-09). Roles: ACCOUNT_ADMIN crea/edita/cierra/renueva fondos familiares y opera cualquier fondo; ACCOUNT_MEMBER opera sus fondos INDIVIDUAL y en los familiares solo aporta y anula/reemplaza SUS PROPIOS aportes \
        (403 FUND_OPERATION_NOT_ALLOWED; cuenta financiera ajena 403 FUND_FINANCIAL_ACCOUNT_NOT_ALLOWED). Privacidad: los fondos individuales de otros no se listan (404 FUND_NOT_FOUND al pedirlos); solo existe un agregado sin detalle en /funds/availability. \
        POST /funds y /funds/{id}/renew: 201 al crear, 200 en replay de la misma idempotencyKey (replayed=true), 409 IDEMPOTENCY_KEY_REUSED con distinto contenido. close/reopen/archive repetidos: 200 replayed=true sin escribir. \
        Errores: {code,message,details}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/funds")
public class FundsController {

    private final FundUseCase funds;
    private final FundQueryUseCase queries;

    public FundsController(FundUseCase funds, FundQueryUseCase queries) {
        this.funds = funds;
        this.queries = queries;
    }

    @PostMapping
    @Operation(summary = "Crear un fondo (idempotente por idempotencyKey). kind FUTURE_EXPENSE|RECURRING|CONTINGENCY, scope FAMILY|INDIVIDUAL; RECURRING exige expectedAmount, recurrenceMonths y targetDate (proximo vencimiento)")
    public ResponseEntity<FundView> create(@PathVariable Long accountId, @RequestBody CreateFundRequest r) {
        FundView view = funds.create(accountId, new CreateFund(r.name(), r.kind(), r.scope(), r.ownerParticipantId(), r.heldFinancialAccountId(), r.targetAmount(), r.targetDate(), r.targetDatePrecision(),
                r.expectedAmount(), r.recurrenceMonths(), r.notes(), r.idempotencyKey()));
        return ResponseEntity.status(view.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @Operation(summary = "Listar fondos visibles con saldo, objetivo, faltante, cobertura y aporte sugerido (ciclos EF-07 vigentes de la cuenta; periodType/cycleStartDay opcionales como override)")
    public List<FundView> list(@PathVariable Long accountId, @RequestParam(required = false) FundKind kind, @RequestParam(required = false) FundScope scope, @RequestParam(required = false) FundState state,
                               @RequestParam(required = false) String periodType, @RequestParam(required = false) Integer cycleStartDay) {
        return queries.list(accountId, kind, scope, state, periodType, cycleStartDay);
    }

    @GetMapping("/availability")
    @Operation(summary = "Liquidez total / reservada / libre. free conserva su signo (puede ser negativo: dataWarnings OVER_RESERVED); availableToSpend = max(free,0); reserved NO es dinero disponible. "
            + "Sin liquidez calculable availability=NOT_AVAILABLE. participantId: vista individual (solo administrador o el propio participante). Hereda completeness/limitations de EF-08.")
    public FundAvailabilityView availability(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf, @RequestParam(required = false) Long participantId,
                                             @RequestParam(required = false) String periodType, @RequestParam(required = false) Integer year, @RequestParam(required = false) Integer month, @RequestParam(required = false) Integer cycleStartDay) {
        return queries.availability(accountId, asOf, participantId, periodType, year, month, cycleStartDay);
    }

    @GetMapping("/summary")
    @Operation(summary = "Aporte sugerido por ciclo de todos los fondos activos visibles (suma por ciclo, con rango si hay fechas aproximadas)")
    public FundSummaryView summary(@PathVariable Long accountId, @RequestParam(required = false) String periodType, @RequestParam(required = false) Integer cycleStartDay) {
        return queries.summary(accountId, periodType, cycleStartDay);
    }

    @GetMapping("/{fundId}")
    @Operation(summary = "Detalle de un fondo: balance, target, shortfall, coverage, suggestedContribution, held (con reconciliation informativa) y dataWarnings")
    public FundView get(@PathVariable Long accountId, @PathVariable Long fundId, @RequestParam(required = false) String periodType, @RequestParam(required = false) Integer cycleStartDay) {
        return queries.get(accountId, fundId, periodType, cycleStartDay);
    }

    @GetMapping("/{fundId}/eligible-transfers")
    @Operation(summary = "Transferencias ASSET_TRANSFER ACTIVE hacia la cuenta retenida del fondo con importe restante referenciable (> 0): transferId, date, amount, referenced (aportes TRANSFERRED activos, de cualquier fondo), remaining, cuenta origen. "
            + "replacingMovementId opcional excluye la referencia del aporte que se reemplaza. Solo lectura; misma visibilidad que el fondo (404 FUND_NOT_FOUND); fondo sin cuenta retenida: lista vacia")
    public FundEligibleTransfersView eligibleTransfers(@PathVariable Long accountId, @PathVariable Long fundId, @RequestParam(required = false) Long replacingMovementId) {
        return queries.eligibleTransfers(accountId, fundId, replacingMovementId);
    }

    @GetMapping("/{fundId}/eligible-card-payments")
    @Operation(summary = "Pagos de tarjeta (LIABILITY_PAYMENT ACTIVE hacia la tarjeta del fondo) con importe restante referenciable (> 0): transferId, date, amount, referenced (retiros activos de TODOS los fondos), remaining, cuenta origen. "
            + "replacingMovementId opcional excluye la referencia del retiro que se reemplaza. Solo lectura; misma visibilidad que el fondo (404 FUND_NOT_FOUND); fondo sin tarjeta: lista vacia")
    public com.easyfinance.funds.application.response.FundViews.FundEligibleCardPaymentsView eligibleCardPayments(@PathVariable Long accountId, @PathVariable Long fundId, @RequestParam(required = false) Long replacingMovementId) {
        return queries.eligibleCardPayments(accountId, fundId, replacingMovementId);
    }

    @PatchMapping("/{fundId}")
    @Operation(summary = "Editar nombre, notas u objetivo (version optimista, 409 FUND_VERSION_CONFLICT). Un cambio de objetivo queda en el historial (ADJUSTMENT)")
    public FundView update(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody UpdateFundRequest r) {
        return funds.update(accountId, fundId, new UpdateFund(r.version(), r.name(), r.notes(), r.targetAmount(), r.targetDate(), r.targetDatePrecision(), r.expectedAmount(), r.recurrenceMonths(), r.clearTarget(), r.cardFinancialAccountId(), r.clearCardFinancialAccount()));
    }

    @PostMapping("/{fundId}/close")
    @Operation(summary = "Cerrar un fondo ACTIVE (conserva movimientos y saldo; se puede reabrir o renovar). Con saldo > 0 deja de reservar ese dinero, por lo que exige confirmReleaseBalance=true y reason (422 FUND_CLOSE_REQUIRES_CONFIRMATION, details.balance); queda en auditoria (reserveReleased) y en availability.dataWarnings RESERVE_RELEASED_BY_CLOSE")
    public FundView close(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody(required = false) FundStateChangeRequest r) {
        return funds.changeState(accountId, fundId, "CLOSE", r == null ? null : r.reason(), r != null && Boolean.TRUE.equals(r.confirmReleaseBalance()));
    }

    @PostMapping("/{fundId}/reopen")
    @Operation(summary = "Reabrir un fondo CLOSED conservando su saldo")
    public FundView reopen(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody(required = false) FundStateChangeRequest r) {
        return funds.changeState(accountId, fundId, "REOPEN", r == null ? null : r.reason(), false);
    }

    @PostMapping("/{fundId}/archive")
    @Operation(summary = "Archivar (final) un fondo con saldo cero (422 FUND_BALANCE_NOT_ZERO en otro caso)")
    public FundView archive(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody(required = false) FundStateChangeRequest r) {
        return funds.changeState(accountId, fundId, "ARCHIVE", r == null ? null : r.reason(), false);
    }

    @PostMapping("/{fundId}/renew")
    @Operation(summary = "Renovar meta y vencimiento de un fondo ACTIVE o CLOSED (lo reabre) conservando movimientos y saldo remanente; guarda el objetivo anterior en el historial. Idempotente por idempotencyKey")
    public ResponseEntity<FundRenewalResult> renew(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody RenewFundRequest r) {
        FundRenewalResult result = funds.renew(accountId, fundId, new RenewFund(r.targetAmount(), r.targetDate(), r.targetDatePrecision(), r.expectedAmount(), r.recurrenceMonths(), r.reason(), r.idempotencyKey()));
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }

    @GetMapping("/{fundId}/target-history")
    @Operation(summary = "Historial de objetivos del fondo (renovaciones y ajustes) con el saldo en cada cambio")
    public List<FundTargetHistoryView> history(@PathVariable Long accountId, @PathVariable Long fundId) {
        return funds.history(accountId, fundId);
    }
}
