package com.easyfinance.analytics.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;

public record CashflowItemDto(
        String period,
        BigDecimal totalIncome,
        BigDecimal simpleExpenseOutflow,
        BigDecimal debtPaymentOutflow,
        BigDecimal totalOutflow,
        BigDecimal netCashflow,
        @Schema(description = "Solo con groupBy=CYCLE: inicio (inclusivo) del ciclo completo.")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        LocalDate periodStart,
        @Schema(description = "Solo con groupBy=CYCLE: fin (inclusivo) del ciclo completo.")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        LocalDate periodEnd
) {
}
