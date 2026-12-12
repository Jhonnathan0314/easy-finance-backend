package com.easyfinance.liquidity.entrypoint.rest;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Reconciliations;
import com.easyfinance.liquidity.application.response.LiquidityViews.ReconciliationPreviewView;
import com.easyfinance.liquidity.application.response.LiquidityViews.ReconciliationView;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.CancelReconciliationRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.CreateReconciliationRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.ExplainReconciliationRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.ReconciliationPreviewRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Balance reconciliation (EF-08)", description = """
        Conciliacion saldo declarado vs calculado de una cuenta financiera. Solo ADMIN (lectura del historial: miembros). SIN ajustes automaticos. preview (solo lectura) devuelve calculado, diferencia, \
        unassignedAmount aparte (differenceAfterUnassigned), completeness (COMPLETE|PARTIAL) con limitations[] persistidas (EF-09), dataWarnings (UNASSIGNED_MOVEMENTS) y planHash. \
        POST /reconciliations {asOfDate, declaredBalance, idempotencyKey, planHash}: 201, replay 200, 409 RECONCILIATION_PREVIEW_STALE si cambiaron los movimientos, 409 IDEMPOTENCY_KEY_REUSED. \
        Estados MATCHED, DIFFERENCE_OPEN, DIFFERENCE_EXPLAINED, CANCELLED; causeCode: UNREGISTERED_MOVEMENT, TIMING, BANK_FEE, PENDING_EF09, DATA_ERROR, OTHER. stale=true si cambiaron los movimientos desde la conciliacion.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/financial-accounts/{financialAccountId}/reconciliations")
public class ReconciliationsController {

    private final Reconciliations reconciliations;

    public ReconciliationsController(Reconciliations reconciliations) {
        this.reconciliations = reconciliations;
    }

    @PostMapping("/preview")
    @Operation(summary = "Previsualizar la conciliacion (ADMIN, SOLO LECTURA)")
    public ReconciliationPreviewView preview(@PathVariable Long accountId, @PathVariable Long financialAccountId, @Valid @RequestBody ReconciliationPreviewRequest request) {
        return reconciliations.preview(accountId, financialAccountId, new LiquidityPorts.ReconciliationInput(request.asOfDate(), request.declaredBalance()));
    }

    @PostMapping
    @Operation(summary = "Registrar la conciliacion previsualizada (ADMIN; idempotente; protegida por planHash)")
    public ResponseEntity<ReconciliationView> create(@PathVariable Long accountId, @PathVariable Long financialAccountId, @Valid @RequestBody CreateReconciliationRequest request) {
        ReconciliationView view = reconciliations.create(accountId, financialAccountId,
                new LiquidityPorts.CreateReconciliation(request.asOfDate(), request.declaredBalance(), request.idempotencyKey(), request.planHash()));
        return ResponseEntity.status(view.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @Operation(summary = "Historial de conciliaciones de la cuenta financiera (miembros)")
    public List<ReconciliationView> list(@PathVariable Long accountId, @PathVariable Long financialAccountId) {
        return reconciliations.list(accountId, financialAccountId);
    }

    @PostMapping("/{reconciliationId}/explain")
    @Operation(summary = "Explicar una diferencia abierta con causa y nota (ADMIN; no crea ajustes)")
    public ReconciliationView explain(@PathVariable Long accountId, @PathVariable Long financialAccountId, @PathVariable Long reconciliationId,
                                      @Valid @RequestBody ExplainReconciliationRequest request) {
        return reconciliations.explain(accountId, financialAccountId, reconciliationId, request.causeCode(), request.note());
    }

    @PostMapping("/{reconciliationId}/cancel")
    @Operation(summary = "Anular una conciliacion (ADMIN; idempotente)")
    public ReconciliationView cancel(@PathVariable Long accountId, @PathVariable Long financialAccountId, @PathVariable Long reconciliationId,
                                     @Valid @RequestBody(required = false) CancelReconciliationRequest request) {
        return reconciliations.cancel(accountId, financialAccountId, reconciliationId, request == null ? null : request.reason());
    }
}
