package com.easyfinance.liquidity.entrypoint.rest;

import com.easyfinance.liquidity.application.port.in.LiquidityPorts;
import com.easyfinance.liquidity.application.port.in.LiquidityPorts.Transfers;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
import com.easyfinance.liquidity.application.response.LiquidityViews.TransferView;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.CancelRequest;
import com.easyfinance.liquidity.entrypoint.rest.dto.LiquidityRequests.CreateTransferRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@Tag(name = "Account transfers (EF-08)", description = """
        Transferencias entre cuentas financieras: no crean gastos ni ingresos. transferKind se deriva (ASSET_TRANSFER liquida->liquida, subtipo CASH_WITHDRAWAL si el destino es efectivo; \
        LIABILITY_PAYMENT liquida->tarjeta de credito). Escritura: ADMIN cualquier par; MEMBER solo entre cuentas de las que es titular (403 TRANSFER_NOT_ALLOWED). Lectura: miembros. \
        POST /transfers: 201 al crear, 200 en replay de la misma idempotencyKey (sin escribir ni auditar), 409 IDEMPOTENCY_KEY_REUSED con distinto cuerpo. \
        Errores 422: TRANSFER_SAME_ACCOUNT, TRANSFER_ACCOUNT_INACTIVE, TRANSFER_DATE_IN_FUTURE, TRANSFER_BEFORE_OPENING, TRANSFER_SOURCE_NOT_LIQUID, TRANSFER_ACCOUNT_NOT_INITIALIZED, TRANSFER_AMOUNT_INVALID. Errores: {code,message}.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/transfers")
public class TransfersController {

    private final Transfers transfers;

    public TransfersController(Transfers transfers) {
        this.transfers = transfers;
    }

    @PostMapping
    @Operation(summary = "Crear transferencia entre cuentas financieras (idempotente por idempotencyKey)")
    public ResponseEntity<TransferView> create(@PathVariable Long accountId, @Valid @RequestBody CreateTransferRequest request) {
        TransferView view = transfers.create(accountId, new LiquidityPorts.CreateTransfer(request.fromFinancialAccountId(), request.toFinancialAccountId(), request.amount(),
                request.transferDate(), request.description(), request.idempotencyKey()));
        return ResponseEntity.status(view.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(view);
    }

    @GetMapping
    @Operation(summary = "Listar transferencias (miembros)")
    public PageView<TransferView> list(@PathVariable Long accountId, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @RequestParam(required = false) Long financialAccountId,
                                       @RequestParam(required = false) String kind, @RequestParam(required = false) String status,
                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return transfers.list(accountId, from, to, financialAccountId, kind, status, page, size);
    }

    @PostMapping("/{transferId}/cancel")
    @Operation(summary = "Anular una transferencia con motivo (idempotente: ya anulada -> 200 sin escribir)")
    public TransferView cancel(@PathVariable Long accountId, @PathVariable Long transferId, @Valid @RequestBody CancelRequest request) {
        return transfers.cancel(accountId, transferId, request.reason());
    }
}
