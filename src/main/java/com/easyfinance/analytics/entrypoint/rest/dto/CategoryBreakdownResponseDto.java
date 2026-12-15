package com.easyfinance.analytics.entrypoint.rest.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

public record CategoryBreakdownResponseDto(
        Long accountId,
        LocalDate from,
        LocalDate to,
        List<CategoryAmountItemDto> items,
        @Schema(description = "Solo en ingresos por categoria: ASSIGNED (defecto, por periodo financiero) o RECEIVED (fecha de recepcion).")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String incomeBasis,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        IncomeBridgeDto incomeBridge
) {
}
