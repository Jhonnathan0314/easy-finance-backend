package com.easyfinance.funds.entrypoint.rest;

import com.easyfinance.funds.application.response.FundViews.FundMovementResult;
import com.easyfinance.funds.application.response.FundViews.FundMovementView;
import com.easyfinance.funds.application.usecase.FundMovementUseCase;
import com.easyfinance.funds.application.usecase.FundMovementUseCase.RegisterMovement;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.CancelFundMovementRequest;
import com.easyfinance.funds.entrypoint.rest.dto.FundRequests.RegisterFundMovementRequest;
import com.easyfinance.liquidity.application.response.LiquidityViews.PageView;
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

@Tag(name = "Fund movements (EF-10)", description = """
        Movimientos de fondos: OPENING_BALANCE (saldo inicial declarado, uno por fondo), CONTRIBUTION, WITHDRAWAL y UTILIZATION. Solo fechas exactas no futuras. VIRTUAL = reserva sin mover dinero; TRANSFERRED = el aporte referencia una \
        ASSET_TRANSFER ACTIVE cuyo destino es la cuenta financiera del fondo (la unica transferencia de dinero es la de EF-08). UTILIZATION puede referenciar un gasto (acumulado <= importe efectivo EF-03 del gasto). \
        El saldo del fondo nunca es negativo en ningun instante: 422 FUND_BALANCE_INSUFFICIENT (details: firstNegativeDate, resultingBalance, finalBalance) tambien al anular un aporte o reemplazar un movimiento. \
        Otros 422: FUND_MOVEMENT_DATE_INVALID, FUND_NOT_ACTIVE, FUND_HELD_ACCOUNT_REQUIRED, FUND_TRANSFER_DESTINATION_MISMATCH, FUND_REFERENCE_EXCEEDS_RECORD, FUND_REFERENCE_RECORD_UNAVAILABLE, FUND_OPENING_EXISTS. \
        POST: 201 al crear, 200 en replay de la misma idempotencyKey (replayed=true), 409 IDEMPOTENCY_KEY_REUSED con distinto contenido. Anular: 200 (ya anulado: replayed=true). Los rechazos no escriben ni auditan.""")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/funds/{fundId}/movements")
public class FundMovementsController {

    private final FundMovementUseCase movements;

    public FundMovementsController(FundMovementUseCase movements) {
        this.movements = movements;
    }

    private static RegisterMovement command(RegisterFundMovementRequest r) {
        return new RegisterMovement(r.movementType(), r.amount(), r.movementDate(), r.fundingMode(), r.transferId(), r.expenseId(), r.participantId(), r.reason(), r.idempotencyKey(), r.cardPaymentTransferId());
    }

    @PostMapping
    @Operation(summary = "Registrar un movimiento del fondo (idempotente por idempotencyKey)")
    public ResponseEntity<FundMovementResult> register(@PathVariable Long accountId, @PathVariable Long fundId, @RequestBody RegisterFundMovementRequest r) {
        FundMovementResult result = movements.register(accountId, fundId, command(r));
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }

    @GetMapping
    @Operation(summary = "Listar los movimientos de un fondo (status ACTIVE|CANCELLED opcional)")
    public PageView<FundMovementView> list(@PathVariable Long accountId, @PathVariable Long fundId, @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "50") int size) {
        return movements.list(accountId, fundId, status, page, size);
    }

    @PostMapping("/{movementId}/cancel")
    @Operation(summary = "Anular un movimiento con motivo (rechazado si dejaria el saldo negativo en cualquier fecha)")
    public FundMovementResult cancel(@PathVariable Long accountId, @PathVariable Long fundId, @PathVariable Long movementId, @RequestBody CancelFundMovementRequest r) {
        return movements.cancel(accountId, fundId, movementId, r.reason());
    }

    @PostMapping("/{movementId}/replace")
    @Operation(summary = "Reemplazar un movimiento ACTIVE por otro (anula el anterior y registra el nuevo atomicamente; el saldo se valida sobre el resultado)")
    public ResponseEntity<FundMovementResult> replace(@PathVariable Long accountId, @PathVariable Long fundId, @PathVariable Long movementId, @RequestBody RegisterFundMovementRequest r) {
        FundMovementResult result = movements.replace(accountId, fundId, movementId, command(r));
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }
}
