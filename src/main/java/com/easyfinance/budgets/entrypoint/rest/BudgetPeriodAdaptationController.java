package com.easyfinance.budgets.entrypoint.rest;

import com.easyfinance.budgets.application.port.in.BudgetPeriodAdaptationPort;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationApplyView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationPlanView;
import com.easyfinance.budgets.entrypoint.rest.dto.ApplyPeriodAdaptationRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Budget period adaptation (COR-04B)", description = """
        Adaptacion explicita y confirmada del rango (period_type/period_start/period_end) de los presupuestos existentes al resolver OPERATIVO de la cuenta (configuracion vigente + pendiente). \
        Solo ADMIN activo de una cuenta ACTIVA (MEMBER -> 403 ACCOUNT_ADMIN_REQUIRED, cuenta archivada -> 403 ACCOUNT_NOT_ACTIVE, no miembro -> 404 ACCOUNT_NOT_FOUND). \
        Solo cambia period_type/period_start/period_end de budgets: nunca subpresupuestos, impactos, gastos, ingresos, pagos ni fechas. \
        GET preview: solo lectura. POST apply {planHash}: una transaccion bajo bloqueo de la cuenta; hash vigente -> aplica (200 APPLIED); hash ya aplicado -> 200 ALREADY_APPLIED sin escribir; \
        hash distinto no aplicado -> 409 BUDGET_ADAPTATION_PLAN_STALE; plan con bloqueos -> 422 BUDGET_ADAPTATION_BLOCKED (details con cada bloqueo: BUDGET_PERIOD_CLOSED, BUDGET_IMPACT_PENDING, \
        BUDGET_IMPACT_OUT_OF_RANGE, BUDGET_PERIOD_OVERLAP, BUDGET_ADAPTATION_ORDER_UNSATISFIABLE). Errores: {code,message}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/budgets/period-adaptation")
public class BudgetPeriodAdaptationController {

    private final BudgetPeriodAdaptationPort port;

    public BudgetPeriodAdaptationController(BudgetPeriodAdaptationPort port) {
        this.port = port;
    }

    @GetMapping("/preview")
    @Operation(summary = "Plan de adaptacion de los presupuestos al resolver operativo (ADMIN, SOLO LECTURA)")
    public AdaptationPlanView preview(@PathVariable Long accountId) {
        return port.preview(accountId);
    }

    @PostMapping("/apply")
    @Operation(summary = "Aplicar el plan confirmado por planHash (ADMIN; todo o nada; idempotente por planHash)")
    public AdaptationApplyView apply(@PathVariable Long accountId, @Valid @RequestBody ApplyPeriodAdaptationRequest request) {
        return port.apply(accountId, request.planHash());
    }
}
