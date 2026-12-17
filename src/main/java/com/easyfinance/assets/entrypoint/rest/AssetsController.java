package com.easyfinance.assets.entrypoint.rest;

import com.easyfinance.assets.application.response.AssetViews.AssetResult;
import com.easyfinance.assets.application.response.AssetViews.AssetView;
import com.easyfinance.assets.application.response.AssetViews.CapitalizationCandidateView;
import com.easyfinance.assets.application.response.AssetViews.DebtLinkResult;
import com.easyfinance.assets.application.response.AssetViews.DebtLinkView;
import com.easyfinance.assets.application.response.AssetViews.DebtAllocationOption;
import com.easyfinance.assets.application.response.AssetViews.AssetFinancingView;
import com.easyfinance.assets.application.response.AssetViews.OwnershipResult;
import com.easyfinance.assets.application.response.AssetViews.OwnershipView;
import com.easyfinance.assets.application.response.AssetViews.ValuationResult;
import com.easyfinance.assets.application.response.AssetViews.ValuationView;
import com.easyfinance.assets.application.usecase.AssetCapitalizationUseCase;
import com.easyfinance.assets.application.usecase.AssetRecordsUseCase;
import com.easyfinance.assets.application.usecase.AssetRecordsUseCase.OwnershipCommand;
import com.easyfinance.assets.application.usecase.AssetRecordsUseCase.ValuationCommand;
import com.easyfinance.assets.application.usecase.AssetUseCase;
import com.easyfinance.assets.application.usecase.AssetFinancingUseCase;
import com.easyfinance.assets.application.usecase.AssetUseCase.CreateAsset;
import com.easyfinance.assets.application.usecase.AssetUseCase.UpdateAsset;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.AssetReasonRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.AssetStateChangeRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.CreateAssetRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.DebtLinkRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.OwnershipRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.UpdateAssetRequest;
import com.easyfinance.assets.entrypoint.rest.dto.AssetRequests.ValuationRequest;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Tag(name = "Assets (EF-12)", description = """
        Activos no financieros (vivienda, lote, vehiculo, bienes, participaciones) con valoraciones DECLARADAS, propiedad versionada por fecha y vinculos informativos a deudas. El valor de un activo NO se guarda: es la ultima \
        valoracion declarada <= la fecha x el porcentaje de propiedad vigente (escalon, sin interpolacion ni extrapolacion hacia atras). Antes de la primera valoracion el activo es NOT_RECOGNIZED (excluido, nunca cero). Las mejoras \
        y adquisiciones capitalizadas NUNCA aumentan el valor comercial: solo informan costBasis, improvementsSinceValuation e investmentNotYetValued. Roles: ACCOUNT_ADMIN administra todo; ACCOUNT_MEMBER solo sus activos INDIVIDUAL \
        (403 ASSET_OPERATION_NOT_ALLOWED); lectura para cualquier miembro activo; cuenta archivada solo lectura. POST con idempotencyKey: 201 al crear, 200 en replay (replayed=true), 409 IDEMPOTENCY_KEY_REUSED con distinto contenido. \
        Los registros son inmutables: solo se anulan (reason) o se reemplazan. 409 ASSET_HAS_ACTIVE_DISPOSAL: la historia hasta una venta activa esta congelada. Errores {code,message}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/assets")
public class AssetsController {

    private final AssetUseCase assets;
    private final AssetRecordsUseCase records;
    private final AssetCapitalizationUseCase capitalizations;
    private final AssetFinancingUseCase financing;

    public AssetsController(AssetUseCase assets, AssetRecordsUseCase records, AssetCapitalizationUseCase capitalizations, AssetFinancingUseCase financing) {
        this.assets = assets;
        this.records = records;
        this.capitalizations = capitalizations;
        this.financing = financing;
    }

    private static <T> ResponseEntity<T> created(T body, boolean replayed) {
        return ResponseEntity.status(replayed ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    // ------------------------------------------------------------------------------------------------ assets
    @PostMapping
    @Operation(summary = "Crear un activo con su version inicial de propiedad (idempotente). kind REAL_ESTATE|LAND|VEHICLE|MOVABLE|BUSINESS_INTEREST|OTHER; scope FAMILY|INDIVIDUAL; ownershipPercent 0<p<=100 (por defecto 100)")
    public ResponseEntity<AssetResult> create(@PathVariable Long accountId, @RequestBody CreateAssetRequest r) {
        AssetResult result = assets.create(accountId, new CreateAsset(r.name(), r.kind(), r.scope(), r.ownerParticipantId(), r.acquisitionDate(), r.acquisitionDatePrecision(), r.declaredAcquisitionCost(),
                r.ownershipPercent(), r.ownershipEffectiveFrom(), r.notes(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    @GetMapping
    @Operation(summary = "Listar activos (por defecto sin archivados) con valor, costo informativo y advertencias")
    public List<AssetView> list(@PathVariable Long accountId, @RequestParam(required = false) String kind, @RequestParam(required = false) String state, @RequestParam(required = false) String scope) {
        return assets.list(accountId, kind, state, scope);
    }

    @GetMapping("/capitalization-candidates")
    @Operation(summary = "Gastos elegibles para capitalizar (solo lectura): con su importe sin clasificar; nunca reclasifica nada")
    public PageView<CapitalizationCandidateView> candidates(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) BigDecimal minAmount,
                                                            @RequestParam(required = false) Long categoryId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return capitalizations.candidates(accountId, from, to, minAmount, categoryId, page, size);
    }

    @GetMapping("/{assetId}")
    @Operation(summary = "Detalle de un activo")
    public AssetView get(@PathVariable Long accountId, @PathVariable Long assetId) {
        return assets.get(accountId, assetId);
    }

    @GetMapping("/{assetId}/financing")
    @Operation(summary = "Consultar financiación histórica y obligaciones del activo; solo lectura, sin crear movimientos")
    public AssetFinancingView financing(@PathVariable Long accountId, @PathVariable Long assetId) {
        return financing.get(accountId, assetId);
    }

    @PatchMapping("/{assetId}")
    @Operation(summary = "Editar nombre, notas, fecha / costo de adquisicion declarado (concurrencia optimista por version; 409 ASSET_VERSION_CONFLICT)")
    public AssetResult update(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody UpdateAssetRequest r) {
        return assets.update(accountId, assetId, new UpdateAsset(r.version(), r.name(), r.notes(), r.acquisitionDate(), r.acquisitionDatePrecision(), r.declaredAcquisitionCost()));
    }

    @PostMapping("/{assetId}/archive")
    @Operation(summary = "Archivar un activo (solo si no tiene valor vigente: vendido o nunca valorado)")
    public AssetResult archive(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody AssetStateChangeRequest r) {
        return assets.archive(accountId, assetId, r.version());
    }

    @PostMapping("/{assetId}/reopen")
    @Operation(summary = "Reabrir un activo archivado")
    public AssetResult reopen(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody AssetStateChangeRequest r) {
        return assets.reopen(accountId, assetId, r.version());
    }

    // ------------------------------------------------------------------------------------------------ valuations
    @PostMapping("/{assetId}/valuations")
    @Operation(summary = "Declarar una valoracion del 100 % del bien a una fecha exacta no futura (una ACTIVE por activo y fecha: 409 ASSET_VALUATION_DATE_DUPLICATED; exige propiedad vigente: 422 ASSET_OWNERSHIP_NOT_DEFINED)")
    public ResponseEntity<ValuationResult> createValuation(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody ValuationRequest r) {
        ValuationResult result = records.createValuation(accountId, assetId, new ValuationCommand(r.valuationDate(), r.amount(), r.method(), r.sourceNote(), r.reason(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    @GetMapping("/{assetId}/valuations")
    @Operation(summary = "Listar valoraciones (status ACTIVE|CANCELLED opcional)")
    public List<ValuationView> valuations(@PathVariable Long accountId, @PathVariable Long assetId, @RequestParam(required = false) String status) {
        return records.valuations(accountId, assetId, status);
    }

    @PostMapping("/{assetId}/valuations/{valuationId}/cancel")
    @Operation(summary = "Anular una valoracion con motivo (409 ASSET_HAS_ACTIVE_DISPOSAL si es anterior o igual a una venta activa)")
    public ValuationResult cancelValuation(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long valuationId, @RequestBody AssetReasonRequest r) {
        return records.cancelValuation(accountId, assetId, valuationId, r.reason());
    }

    @PostMapping("/{assetId}/valuations/{valuationId}/replace")
    @Operation(summary = "Reemplazar una valoracion ACTIVE (anula la anterior y registra la nueva atomicamente; reason obligatorio)")
    public ResponseEntity<ValuationResult> replaceValuation(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long valuationId, @RequestBody ValuationRequest r) {
        ValuationResult result = records.replaceValuation(accountId, assetId, valuationId, new ValuationCommand(r.valuationDate(), r.amount(), r.method(), r.sourceNote(), r.reason(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    // ------------------------------------------------------------------------------------------------ ownership
    @PostMapping("/{assetId}/ownership")
    @Operation(summary = "Ajuste de propiedad: nueva version del porcentaje del hogar desde effectiveFrom (origin ADJUSTMENT; una ACTIVE por fecha). No es ingreso ni consumo")
    public ResponseEntity<OwnershipResult> createOwnership(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody OwnershipRequest r) {
        OwnershipResult result = records.createOwnership(accountId, assetId, new OwnershipCommand(r.effectiveFrom(), r.percent(), r.reason(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    @GetMapping("/{assetId}/ownership")
    @Operation(summary = "Listar versiones de propiedad (status opcional)")
    public List<OwnershipView> ownership(@PathVariable Long accountId, @PathVariable Long assetId, @RequestParam(required = false) String status) {
        return records.ownership(accountId, assetId, status);
    }

    @PostMapping("/{assetId}/ownership/{versionId}/cancel")
    @Operation(summary = "Anular una version de propiedad con motivo (las creadas por una venta se anulan anulando la venta)")
    public OwnershipResult cancelOwnership(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long versionId, @RequestBody AssetReasonRequest r) {
        return records.cancelOwnership(accountId, assetId, versionId, r.reason());
    }

    @PostMapping("/{assetId}/ownership/{versionId}/replace")
    @Operation(summary = "Reemplazar una version de propiedad ACTIVE (reason obligatorio)")
    public ResponseEntity<OwnershipResult> replaceOwnership(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long versionId, @RequestBody OwnershipRequest r) {
        OwnershipResult result = records.replaceOwnership(accountId, assetId, versionId, new OwnershipCommand(r.effectiveFrom(), r.percent(), r.reason(), r.idempotencyKey()));
        return created(result, result.replayed());
    }

    // ------------------------------------------------------------------------------------------------ debt links
    @PostMapping("/{assetId}/debt-links")
    @Operation(summary = "Vincular una deuda al activo (INFORMATIVO: no suma ni resta importes; una deuda tiene a lo sumo un vinculo ACTIVE: 422 ASSET_DEBT_ALREADY_LINKED)")
    public ResponseEntity<DebtLinkResult> createDebtLink(@PathVariable Long accountId, @PathVariable Long assetId, @RequestBody DebtLinkRequest r) {
        DebtLinkResult result = records.createDebtLink(accountId, assetId, r.debtId(), r.allocationPercent(), r.idempotencyKey());
        return created(result, result.replayed());
    }

    @GetMapping("/{assetId}/debt-links")
    @Operation(summary = "Listar vinculos activo-deuda")
    public List<DebtLinkView> debtLinks(@PathVariable Long accountId, @PathVariable Long assetId, @RequestParam(required = false) String status) {
        return records.debtLinks(accountId, assetId, status);
    }

    @GetMapping("/debt-allocation-options")
    @Operation(summary = "Listar deudas no anuladas con porcentaje de asignación disponible")
    public List<DebtAllocationOption> debtAllocationOptions(@PathVariable Long accountId, @RequestParam(required = false) Long excludingAssetId) {
        return records.debtAllocationOptions(accountId, excludingAssetId);
    }

    @PostMapping("/{assetId}/debt-links/{linkId}/cancel")
    @Operation(summary = "Anular un vinculo activo-deuda con motivo")
    public DebtLinkResult cancelDebtLink(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long linkId, @RequestBody AssetReasonRequest r) {
        return records.cancelDebtLink(accountId, assetId, linkId, r.reason());
    }

    @PostMapping("/{assetId}/debt-links/{linkId}/replace")
    @Operation(summary = "Reemplazar la asignación de un vínculo de deuda sin modificar pagos ni movimientos")
    public ResponseEntity<DebtLinkResult> replaceDebtLink(@PathVariable Long accountId, @PathVariable Long assetId, @PathVariable Long linkId, @RequestBody DebtLinkRequest r) {
        DebtLinkResult result = records.replaceDebtLink(accountId, assetId, linkId, r.debtId(), r.allocationPercent(), r.reason(), r.idempotencyKey());
        return created(result, result.replayed());
    }
}
