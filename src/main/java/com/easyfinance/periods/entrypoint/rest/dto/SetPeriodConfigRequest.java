package com.easyfinance.periods.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = """
        CICLOS-01 F2: aplica un dia de inicio UNIFORME para todo el historico de la cuenta (ADMIN, cabecera Idempotency-Key). Cuerpo {cycleStartDay, previewHash}: el previewHash sale de \
        GET /period-config/preview?day=; si el estado cambio desde la vista previa -> 409 PERIOD_PREVIEW_STALE. effectiveYear/effectiveMonth son del modelo anterior (vigencia hacia adelante) \
        y devuelven 409 PERIOD_MODEL_UNIFORM. Rango de cycleStartDay (1..28) validado por el dominio: 422 PERIOD_CONFIG_INVALID_DAY.""")
public record SetPeriodConfigRequest(
        @NotNull @Schema(description = "Dia en que abre el ciclo (1 = mes calendario, maximo 28).", example = "15") Integer cycleStartDay,
        @Schema(description = "Hash de la vista previa confirmada (obligatorio).", example = "9f2c...") String previewHash,
        @Schema(description = "Obsoleto (modelo de vigencias hacia adelante): 409 PERIOD_MODEL_UNIFORM.", example = "2027", deprecated = true) Integer effectiveYear,
        @Schema(description = "Obsoleto (modelo de vigencias hacia adelante): 409 PERIOD_MODEL_UNIFORM.", example = "1", deprecated = true) Integer effectiveMonth
) {
}
