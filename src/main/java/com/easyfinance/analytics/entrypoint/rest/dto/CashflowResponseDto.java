package com.easyfinance.analytics.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record CashflowResponseDto(
        Long accountId,
        LocalDate from,
        LocalDate to,
        @Schema(description = "DAY, WEEK, MONTH (calendario) o CYCLE (ciclos financieros; etiqueta YYYY-MM = mes de cierre).")
        String groupBy,
        List<CashflowItemDto> items,
        @Schema(description = "Solo con groupBy=CYCLE: modo con el que se cortaron los ciclos (FINANCIAL_CYCLE por defecto, CALENDAR_MONTH o RETROSPECTIVE_CYCLE).")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String periodType,
        @Schema(description = "Base de ingresos de totalIncome: ASSIGNED (periodo financiero efectivo; por defecto con groupBy=CYCLE) o RECEIVED (fecha de recepcion; siempre con DAY/WEEK/MONTH).")
        String incomeBasis
) {
}
