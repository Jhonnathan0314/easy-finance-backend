package com.easyfinance.budgets.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;

public record BudgetResponseDto(
        Long id,
        Long accountId,
        @Schema(description = "Etiqueta: ano del MES DE CIERRE del periodo.") Integer year,
        @Schema(description = "Etiqueta: mes (1..12) de CIERRE del periodo.") Integer month,
        String name,
        String status,
        @Schema(description = "CALENDAR_MONTH o FINANCIAL_CYCLE: tipo del snapshot inmutable del presupuesto.") String periodType,
        @Schema(description = "Inicio (inclusivo) del snapshot con el que se ejecuta el presupuesto.") LocalDate periodStart,
        @Schema(description = "Fin (inclusivo) del snapshot con el que se ejecuta el presupuesto.") LocalDate periodEnd,
        @Schema(description = "true si el ciclo es de transicion (duracion distinta de la regular por un cambio del dia de inicio).") Boolean transition,
        Instant createdAt,
        Instant updatedAt
) {
    public BudgetResponseDto(Long id, Long accountId, Integer year, Integer month, String name, String status, Instant createdAt, Instant updatedAt) {
        this(id, accountId, year, month, name, status, null, null, null, null, createdAt, updatedAt);
    }
}
