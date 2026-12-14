package com.easyfinance.forecasts.application.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class ForecastViews {
    private ForecastViews() {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Amount(BigDecimal value, String certainty) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ForecastTotals(Amount income, Amount consumption, Amount capital, Amount interest, Amount cashIn, Amount cashOut,
                                 Amount committed, Amount budgetPlanned, Amount executed, Amount operationalDeficit, Amount liquidityDeficit,
                                 Amount receivablesCapital, Amount receivablesInterest, Amount pendingBudget) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ForecastPeriod(String label, LocalDate start, LocalDate end, ForecastTotals confirmed, ForecastTotals estimated,
                                 ForecastTotals unknown, Amount cashOpening, Amount cashClosing, Amount reserved, Amount freeLiquidity,
                                 List<String> warnings) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ForecastView(Long accountId, LocalDate asOf, String scenario, int horizon, String periodType,
                               Amount openingLiquidity, Amount accumulatedDelta, Amount projectedLiquidity,
                               List<ForecastPeriod> periods, List<String> assumptions, List<String> warnings,
                               String completeness) {}
}
