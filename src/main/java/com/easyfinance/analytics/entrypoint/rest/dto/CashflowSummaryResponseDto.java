package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record CashflowSummaryResponseDto(
        Long accountId,
        LocalDate from,
        LocalDate to,
        BigDecimal totalIncome,
        BigDecimal totalSimpleExpenseOutflow,
        @Schema(description = "Debt payments counted as cash outflow (cashflowTreatment=CASH_OUTFLOW only).")
        BigDecimal totalDebtPaymentOutflow,
        BigDecimal totalOutflow,
        @Schema(description = "Approximate net cash flow: income minus totalOutflow. Does not subtract ALREADY_WITHHELD debt payments. Not a real bank balance.")
        BigDecimal netCashflow,
        @Schema(description = "Debt payments already withheld from the registered income (cashflowTreatment=ALREADY_WITHHELD). They reduce the debt but are not subtracted again from net cash flow.")
        BigDecimal totalDebtPaymentAlreadyWithheld,
        @Schema(description = "Informational EF-03 reconciliation figures (all non-negative, not necessarily additive). Zero when the period has no reconciliations.")
        ReconciliationSummaryDto reconciliation,
        Instant generatedAt,
        @Schema(description = "Base de ingresos de totalIncome y netCashflow: ASSIGNED (periodo financiero efectivo, por defecto) o RECEIVED (fecha de recepcion, caja real).")
        String incomeBasis,
        @Schema(description = "Ingresos del rango por fecha de recepcion (caja), siempre presente.")
        BigDecimal receivedIncome,
        @Schema(description = "Ingresos asignados al periodo financiero (inicio de la ventana de su periodo efectivo dentro de [from,to]), siempre presente.")
        BigDecimal assignedIncome,
        @Schema(description = "receivedIncome menos totalOutflow: neto de caja real por fecha de recepcion.")
        BigDecimal netReceivedCashflow,
        @Schema(description = "Informativo: los mismos ingresos del rango por fecha de recepcion y por periodo financiero.")
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        IncomeBridgeDto incomeBridge
) {
}
