package com.easyfinance.receivables.entrypoint.rest;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.application.port.in.ReceivablePorts.*;
import com.easyfinance.receivables.application.response.ReceivableResponses.*;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.ReceivableState;
import com.easyfinance.receivables.entrypoint.rest.dto.ReceivableRequests.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/** Receivables (cuentas por cobrar a terceros), EF-06. 201 on creation, 200 on an idempotent replay. */
@Tag(name = "Receivables (EF-06)", description = """
        Cuentas por cobrar a terceros. Auth: Bearer JWT; lectura = miembro ACTIVO de la cuenta; escritura = miembro activo de una cuenta ACTIVA \
        (sin diferencias entre ACCOUNT_MEMBER y ACCOUNT_ADMIN, igual que deudas); otra cuenta/no miembro -> 404 ACCOUNT_NOT_FOUND; cuenta inactiva -> 403 ACCOUNT_NOT_ACTIVE.
        Idempotencia: toda escritura de dominio exige 'idempotencyKey' (8-100) en el body; 201 al crear, 200 en replay (replayed=true), 409 IDEMPOTENCY_KEY_CONFLICT si el contenido difiere.
        Importes: COP, maximo 2 decimales, 0..999999999999.99 (mas decimales = 400). Fechas: {date, datePrecision EXACT|MONTH|YEAR|UNKNOWN}; sin fechas futuras (America/Bogota).
        Estados derivados: ACTIVE (saldo>0), PAID (saldo=0 con capital), CANCELLED (terminal). Advertencias no bloqueantes: CHRONOLOGY_INCONCLUSIVE.
        Preview + confirmacion: 'previewHash' opcional; si el estado cambio -> 409 RECEIVABLE_PREVIEW_STALE; las reglas se reevaluan siempre y el hash no autoriza nada.
        El efecto de caja queda registrado pero NO esta integrado al flujo de caja general (EF-09). Errores: {code,message}; 400 validacion, 404, 409 conflicto, 422 regla de negocio.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class ReceivablesController {

    private final CounterpartiesPort counterparties;
    private final ReceivablesPort receivables;
    private final ReceivableMovementsPort movements;
    private final ReceivableTermsPort terms;
    private final ReceivableSummaryPort summary;

    public ReceivablesController(CounterpartiesPort counterparties, ReceivablesPort receivables, ReceivableMovementsPort movements,
                                 ReceivableTermsPort terms, ReceivableSummaryPort summary) {
        this.counterparties = counterparties;
        this.receivables = receivables;
        this.movements = movements;
        this.terms = terms;
        this.summary = summary;
    }

    // ---- counterparties
    @PostMapping("/counterparties")
    @Operation(summary = "Crear contraparte (tercero)")
    public ResponseEntity<CounterpartyResult> createCounterparty(@PathVariable Long accountId, @Valid @RequestBody CounterpartyRequest r) {
        CounterpartyResult res = counterparties.create(new CreateCounterparty(accountId, r.idempotencyKey(), r.name(), r.relationship(), r.notes()));
        return ResponseEntity.status(res.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @GetMapping("/counterparties")
    @Operation(summary = "Listar contrapartes")
    public List<CounterpartyView> listCounterparties(@PathVariable Long accountId, @RequestParam(required = false) CounterpartyStatus status) {
        return counterparties.list(accountId, status);
    }

    @GetMapping("/counterparties/{id}")
    @Operation(summary = "Consultar contraparte")
    public CounterpartyView getCounterparty(@PathVariable Long accountId, @PathVariable Long id) {
        return counterparties.get(accountId, id);
    }

    @PatchMapping("/counterparties/{id}")
    @Operation(summary = "Modificar contraparte (sin efecto si no hay cambios)")
    public CounterpartyView patchCounterparty(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody CounterpartyPatchRequest r) {
        return counterparties.update(new UpdateCounterparty(accountId, id, r.name(), r.relationship(), r.notes()));
    }

    @PostMapping("/counterparties/{id}/deactivate")
    @Operation(summary = "Desactivar contraparte (sin cuentas por cobrar activas)")
    public CounterpartyResult deactivate(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody KeyRequest r) {
        return counterparties.deactivate(new ChangeCounterpartyStatus(accountId, id, r.idempotencyKey()));
    }

    @PostMapping("/counterparties/{id}/reactivate")
    @Operation(summary = "Reactivar contraparte")
    public CounterpartyResult reactivate(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody KeyRequest r) {
        return counterparties.reactivate(new ChangeCounterpartyStatus(accountId, id, r.idempotencyKey()));
    }

    // ---- receivables
    @PostMapping("/receivables")
    @Operation(summary = "Crear cuenta por cobrar con su movimiento de origen (OPENING_BALANCE o DISBURSEMENT) y terminos originales opcionales, en una transaccion")
    public ResponseEntity<ReceivableResult> create(@PathVariable Long accountId, @Valid @RequestBody CreateReceivableRequest r) {
        ReceivableResult res = receivables.create(new CreateReceivable(accountId, r.idempotencyKey(), r.counterpartyId(), r.ownerParticipantId(), r.name(),
                r.description(), r.notes(), r.reportedOriginalPrincipal(), r.priorRecoveryEvidence(), r.originatedDate(), r.originatedPrecision(),
                r.origin().toSpec(), r.initialTerms() == null ? null : r.initialTerms().toSpec()));
        return ResponseEntity.status(res.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @GetMapping("/receivables")
    @Operation(summary = "Listar cuentas por cobrar (paginado; sort: name|outstanding; empate por id)")
    public PageResult<ReceivableView> list(@PathVariable Long accountId, @RequestParam(required = false) ReceivableState state,
                                           @RequestParam(required = false) Long counterpartyId, @RequestParam(required = false) String sort,
                                           @RequestParam(defaultValue = "false") boolean descending, @RequestParam(required = false) Integer page,
                                           @RequestParam(required = false) Integer size) {
        return receivables.list(accountId, state, counterpartyId, sort, descending, page, size);
    }

    @GetMapping("/receivables/summary")
    @Operation(summary = "Resumen: saldos registrados (no liquidez) y movimientos del periodo (maximo 24 meses; fechas parciales y desconocidas por separado)")
    public SummaryResponse summary(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return summary.summary(accountId, from, to);
    }

    @GetMapping("/receivables/{id}")
    @Operation(summary = "Consultar cuenta por cobrar con terminos originales y vigentes")
    public ReceivableView get(@PathVariable Long accountId, @PathVariable Long id) {
        return receivables.get(accountId, id);
    }

    @PatchMapping("/receivables/{id}")
    @Operation(summary = "Modificar metadatos (nombre, descripcion, notas, capital original reportado); no toca el ledger")
    public ReceivableView patch(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody UpdateReceivableRequest r) {
        return receivables.update(new UpdateReceivable(accountId, id, r.name(), r.description(), r.notes(), r.reportedOriginalPrincipal(),
                Boolean.TRUE.equals(r.clearReportedOriginalPrincipal()), r.priorRecoveryEvidence()));
    }

    @PostMapping("/receivables/{id}/cancel")
    @Operation(summary = "Anular cuenta por cobrar (solo sin cobros activos; auditada)")
    public ReceivableResult cancel(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody ReasonRequest r) {
        return receivables.cancel(new CancelReceivable(accountId, id, r.idempotencyKey(), r.reason()));
    }

    // ---- movements
    @GetMapping("/receivables/{id}/movements")
    @Operation(summary = "Historial de movimientos (incluye anulados y reemplazados)")
    public List<MovementView> listMovements(@PathVariable Long accountId, @PathVariable Long id) {
        return movements.list(accountId, id);
    }

    @PostMapping("/receivables/{id}/movements")
    @Operation(summary = "Registrar desembolso o cobro (capital e interes separados; efecto de caja explicito)")
    public ResponseEntity<MovementResult> register(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody RegisterMovementRequest r) {
        MovementResult res = movements.register(new RegisterMovement(accountId, id, r.idempotencyKey(), r.movement().toSpec(), r.previewHash()));
        return ResponseEntity.status(res.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @PostMapping("/receivables/{id}/movements/preview")
    @Operation(summary = "Vista previa de un registro: saldo resultante, advertencias y previewHash")
    public PreviewResult previewRegister(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody PreviewRequest r) {
        return movements.preview(new PreviewMovement(accountId, id, null, r.movement().toSpec(), null));
    }

    @PostMapping("/receivables/{id}/movements/{mid}/cancel")
    @Operation(summary = "Anular un movimiento con motivo (conserva trazabilidad)")
    public MovementResult cancelMovement(@PathVariable Long accountId, @PathVariable Long id, @PathVariable Long mid, @Valid @RequestBody ReasonRequest r) {
        return movements.cancel(new CancelMovement(accountId, id, mid, r.idempotencyKey(), r.reason()));
    }

    @PostMapping("/receivables/{id}/movements/{mid}/replace")
    @Operation(summary = "Reemplazar un movimiento de forma atomica (anula el anterior y registra el nuevo del mismo tipo)")
    public ResponseEntity<MovementResult> replace(@PathVariable Long accountId, @PathVariable Long id, @PathVariable Long mid,
                                                  @Valid @RequestBody ReplaceMovementRequest r) {
        MovementResult res = movements.replace(new ReplaceMovement(accountId, id, mid, r.idempotencyKey(), r.movement().toSpec(), r.reason(), r.previewHash()));
        return ResponseEntity.status(res.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @PostMapping("/receivables/{id}/movements/{mid}/replace/preview")
    @Operation(summary = "Vista previa de un reemplazo y previewHash")
    public PreviewResult previewReplace(@PathVariable Long accountId, @PathVariable Long id, @PathVariable Long mid, @Valid @RequestBody PreviewRequest r) {
        return movements.preview(new PreviewMovement(accountId, id, mid, r.movement().toSpec(), r.reason()));
    }

    // ---- terms
    @GetMapping("/receivables/{id}/terms")
    @Operation(summary = "Historial de versiones de terminos")
    public List<TermsView> listTerms(@PathVariable Long accountId, @PathVariable Long id) {
        return terms.list(accountId, id);
    }

    @PostMapping("/receivables/{id}/terms")
    @Operation(summary = "Registrar terminos (ORIGINAL, AMENDMENT o correccion con replacesVersionId); informativos, no generan calendario ni intereses")
    public ResponseEntity<TermsResult> registerTerms(@PathVariable Long accountId, @PathVariable Long id, @Valid @RequestBody RegisterTermsRequest r) {
        TermsResult res = terms.register(new RegisterTerms(accountId, id, r.idempotencyKey(), r.terms().toSpec()));
        return ResponseEntity.status(res.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @PostMapping("/receivables/{id}/terms/{versionId}/void")
    @Operation(summary = "Anular una version de terminos con motivo")
    public TermsResult voidTerms(@PathVariable Long accountId, @PathVariable Long id, @PathVariable Long versionId, @Valid @RequestBody ReasonRequest r) {
        return terms.voidVersion(new VoidTerms(accountId, id, versionId, r.idempotencyKey(), r.reason()));
    }
}
