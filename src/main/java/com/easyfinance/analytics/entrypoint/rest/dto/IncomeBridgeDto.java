package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

@Schema(description = "Los mismos ingresos leidos de dos formas: received (fecha de recepcion, caja real) y assigned (periodo financiero: asignacion explicita o, si no la hay, la fecha). difference = assigned - received. Sobre el conjunto completo de periodos ambos totales coinciden.")
public record IncomeBridgeDto(BigDecimal received, BigDecimal assigned, BigDecimal difference) {
}
