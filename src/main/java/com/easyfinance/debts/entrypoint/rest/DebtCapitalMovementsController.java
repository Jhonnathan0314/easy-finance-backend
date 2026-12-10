package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.port.in.CancelCapitalMovementPort;
import com.easyfinance.debts.application.port.in.ListCapitalMovementsPort;
import com.easyfinance.debts.application.port.in.RegisterCapitalMovementPort;
import com.easyfinance.debts.entrypoint.rest.dto.DebtCapitalMovementDto;
import com.easyfinance.debts.entrypoint.rest.dto.RegisterCapitalMovementRequest;
import com.easyfinance.debts.entrypoint.rest.dto.RegisterCapitalMovementResponseDto;
import com.easyfinance.debts.entrypoint.rest.mapper.DebtRestMapper;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Capital movements of INTEREST_ONLY debts (EF-05). */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/debts/{debtId}/capital-movements")
public class DebtCapitalMovementsController {

    private final RegisterCapitalMovementPort registerPort;
    private final ListCapitalMovementsPort listPort;
    private final CancelCapitalMovementPort cancelPort;

    public DebtCapitalMovementsController(RegisterCapitalMovementPort registerPort, ListCapitalMovementsPort listPort, CancelCapitalMovementPort cancelPort) {
        this.registerPort = registerPort;
        this.listPort = listPort;
        this.cancelPort = cancelPort;
    }

    @GetMapping
    public List<DebtCapitalMovementDto> list(@PathVariable Long accountId, @PathVariable Long debtId) {
        return listPort.listCapitalMovements(accountId, debtId).stream().map(DebtRestMapper::toDto).toList();
    }

    /** 201 when a movement is created; 200 with the already existing movement and debt when an idempotent retry (same key and content) is replayed. */
    @PostMapping
    public ResponseEntity<RegisterCapitalMovementResponseDto> register(
            @PathVariable Long accountId, @PathVariable Long debtId, @Valid @RequestBody RegisterCapitalMovementRequest request
    ) {
        var response = registerPort.registerCapitalMovement(DebtRestMapper.toCommand(accountId, debtId, request));
        return ResponseEntity.status(response.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(DebtRestMapper.toDto(response));
    }

    @PostMapping("/{movementId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable Long accountId, @PathVariable Long debtId, @PathVariable Long movementId) {
        cancelPort.cancelCapitalMovement(accountId, debtId, movementId);
    }
}
