package com.easyfinance.assets.entrypoint.rest;

import com.easyfinance.assets.application.response.AssetViews.CapitalizationResult;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationView;
import com.easyfinance.assets.application.response.AssetViews.DisposalResult;
import com.easyfinance.assets.application.response.AssetViews.DisposalView;
import com.easyfinance.assets.application.usecase.AssetCapitalizationUseCase;
import com.easyfinance.assets.application.usecase.AssetCapitalizationUseCase.CapitalizationCommand;
import com.easyfinance.assets.application.usecase.AssetDisposalUseCase;
import com.easyfinance.assets.application.usecase.AssetDisposalUseCase.DisposalCommand;
import com.easyfinance.assets.application.usecase.AssetDisposalUseCase.IncomeShare;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.AssetReasonRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.CapitalizationRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.DisposalRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Asset capitalizations and disposals (EF-12)", description = """
        Capitalizaciones: el usuario decide, gasto a gasto, que parte de un gasto existente es ACQUISITION o IMPROVEMENT (sale de consumo y queda como inversion capitalizada en v_financial_events_v3) o MAINTENANCE (solo asocia: sigue \
        siendo consumo). No crea gastos ni mueve dinero y NUNCA cambia el valor comercial del activo (solo las valoraciones declaradas). Gastos elegibles: ACTIVE, SIMPLE o INSTALLMENT, no de pago de deuda. Exclusivo con referencias \
        de dinero prestado (EF_EXPENSE) y con clasificaciones / devoluciones de tarjeta sobre el mismo gasto. 422: CAPITALIZATION_EXPENSE_NOT_ELIGIBLE, CAPITALIZATION_EXCEEDS_RECORD, CAPITALIZATION_EXPENSE_ALREADY_CLASSIFIED, ASSET_NOT_ACTIVE. \
        Ventas: referencian uno o mas ingresos existentes (proceeds = suma); carryingValue = ultima valoracion <= fecha x porcentaje vendido, congelado; recoveryOfValue = min(proceeds, carrying); gainLoss = proceeds - carrying. \
        422: DISPOSAL_REQUIRES_VALUATION, DISPOSAL_PROCEEDS_NOT_FULLY_REFERENCED, DISPOSAL_PERCENT_EXCEEDS_OWNERSHIP, DISPOSAL_DATE_CONFLICT, CASH_REFERENCE_EXCEEDS_RECORD. Editar o anular un gasto / ingreso referenciado: \
        409 RECORD_REFERENCED_BY_ASSET. Los rechazos no escriben ni auditan.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/assets/{assetId}")
public class AssetCapitalizationsController {

    private final AssetCapitalizationUseCase capitalizations;
    private final AssetDisposalUseCase disposals;

    public AssetCapitalizationsController(AssetCapitalizationUseCase capitalizations, AssetDisposalUseCase disposals) {
        this.capitalizations = capitalizations;
        this.disposals = disposals;
    }

    private static CapitalizationCommand command(CapitalizationRequest r) {
        return new CapitalizationCommand(r.treatment(), r.expenseId(), r.amount(), r.reason(), r.idempotencyKey());
    }

    private static <T> ResponseEntity<T> created(T body, boolean replayed) {
        return ResponseEntity.status(replayed ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    @PostMapping("/capitalizations")
    @Operation(summary = "Capitalizar (parte de) un gasto como ACQUISITION, IMPROVEMENT o MAINTENANCE (idempotente por idempotencyKey)")
    public ResponseEntity<CapitalizationResult> create(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody CapitalizationRequest r) {
        CapitalizationResult result = capitalizations.create(accountId, assetId, command(r));
        return created(result, result.replayed());
    }

    @GetMapping("/capitalizations")
    @Operation(summary = "Listar capitalizaciones del activo (status opcional)")
    public List<CapitalizationView> list(@PathVariable Long accountId, @PathVariable Long assetId, @RequestParam(required = false) String status) {
        return capitalizations.list(accountId, assetId, status);
    }

    @PostMapping("/capitalizations/{capitalizationId}/cancel")
    @Operation(summary = "Anular una capitalizacion con motivo (el importe vuelve a consumo)")
    public CapitalizationResult cancel(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long capitalizationId, @RequestBody AssetReasonRequest r) {
        return capitalizations.cancel(accountId, assetId, capitalizationId, r.reason());
    }

    @PostMapping("/capitalizations/{capitalizationId}/replace")
    @Operation(summary = "Reemplazar una capitalizacion ACTIVE (anula la anterior y registra la nueva; reason obligatorio)")
    public ResponseEntity<CapitalizationResult> replace(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long capitalizationId, @RequestBody CapitalizationRequest r) {
        CapitalizationResult result = capitalizations.replace(accountId, assetId, capitalizationId, command(r));
        return created(result, result.replayed());
    }

    @PostMapping("/disposals")
    @Operation(summary = "Registrar la venta total o parcial del activo referenciando ingresos existentes (idempotente). disposedPercent <= porcentaje vigente; una venta parcial crea una version de propiedad")
    public ResponseEntity<DisposalResult> dispose(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody DisposalRequest r) {
        DisposalResult result = disposals.create(accountId, assetId, new DisposalCommand(r.disposalDate(), r.disposedPercent(),
                r.incomes() == null ? null : r.incomes().stream().map(i -> i == null ? null : new IncomeShare(i.incomeId(), i.amount())).toList(), r.notes(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    @GetMapping("/disposals")
    @Operation(summary = "Listar ventas del activo con sus ingresos referenciados (status opcional)")
    public List<DisposalView> listDisposals(@PathVariable Long accountId, @PathVariable Long assetId, @RequestParam(required = false) String status) {
        return disposals.list(accountId, assetId, status);
    }

    @PostMapping("/disposals/{disposalId}/cancel")
    @Operation(summary = "Anular una venta con motivo: libera los ingresos y elimina la version de propiedad DISPOSAL")
    public DisposalResult cancelDisposal(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long disposalId, @RequestBody AssetReasonRequest r) {
        return disposals.cancel(accountId, assetId, disposalId, r.reason());
    }
}
