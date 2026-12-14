package com.easyfinance.forecasts.entrypoint.rest;

import com.easyfinance.forecasts.application.response.ForecastViews.ForecastView;
import com.easyfinance.forecasts.application.usecase.ForecastUseCase;
import com.easyfinance.periods.domain.PeriodType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.math.BigDecimal;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/forecasts")
@Tag(name = "Forecasts (EF-17)", description = "Stateless read-only financial projections; never create financial movements.")
public class ForecastController {
    private final ForecastUseCase useCase;
    public ForecastController(ForecastUseCase useCase) { this.useCase = useCase; }

    @GetMapping
    @Operation(summary = "Read-only projection by financial periods")
    public ForecastView get(@PathVariable long accountId, @RequestParam(required=false) String scenario,
                            @RequestParam(required=false) Integer horizon, @RequestParam(required=false) PeriodType periodType,
                            @RequestParam(required=false) Integer cycleStartDay,
                            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate asOf,
                            @RequestParam(required=false) BigDecimal incomeFactor, @RequestParam(required=false) BigDecimal expenseFactor,
                            @RequestParam(required=false) BigDecimal expectedIncome, @RequestParam(required=false) BigDecimal expectedExpense) {
        return useCase.forecast(accountId, scenario, horizon, periodType, cycleStartDay, asOf, incomeFactor, expenseFactor, expectedIncome, expectedExpense);
    }
}
