package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.port.in.GetInterestProjectionPort;
import com.easyfinance.debts.entrypoint.rest.dto.InterestProjectionResponseDto;
import com.easyfinance.debts.entrypoint.rest.mapper.DebtRestMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

/** Read-only expected-interest simulation (EF-05). Never writes. */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/debts/{debtId}/interest-projection")
public class DebtInterestProjectionController {

    private final GetInterestProjectionPort projectionPort;

    public DebtInterestProjectionController(GetInterestProjectionPort projectionPort) {
        this.projectionPort = projectionPort;
    }

    @GetMapping
    public InterestProjectionResponseDto project(
            @PathVariable Long accountId, @PathVariable Long debtId, @RequestParam(required = false) BigDecimal extraCapital
    ) {
        return DebtRestMapper.toDto(projectionPort.getInterestProjection(accountId, debtId, extraCapital));
    }
}
