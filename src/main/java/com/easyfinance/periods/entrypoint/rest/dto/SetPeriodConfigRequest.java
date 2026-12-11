package com.easyfinance.periods.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Nueva vigencia del ciclo financiero. Range of cycleStartDay (1..28) is validated by the domain: 422 PERIOD_CONFIG_INVALID_DAY.")
public record SetPeriodConfigRequest(
        @NotNull @Schema(description = "Dia en que abre el ciclo (1 = mes calendario, maximo 28).", example = "15") Integer cycleStartDay,
        @NotNull @Schema(description = "Ano de la etiqueta (mes de cierre) del primer ciclo que usa ese dia.", example = "2027") Integer effectiveYear,
        @NotNull @Schema(description = "Mes (1..12) de la etiqueta del primer ciclo que usa ese dia.", example = "1") Integer effectiveMonth
) {
}
