package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record RegisterDebtPaymentRequest(
        @NotNull DebtPaymentTypeDto paymentType,
        @NotNull @DecimalMin(value = "0.00") BigDecimal capitalAmount,
        @DecimalMin(value = "0.00") BigDecimal interestAmount,
        @NotNull LocalDate paymentDate,
        @Size(max = 1000) String notes,
        Boolean createExpense,
        Long categoryId,
        Long paymentMethodId,
        @Size(max = 500) String expenseDescription,
        @Schema(description = "How the payment counts in cash analytics. Optional; omitted or null means CASH_OUTFLOW (legacy behavior). ALREADY_WITHHELD means the amount was withheld before the registered income arrived (e.g. payroll libranza); it cannot be combined with createExpense=true (HTTP 422, code DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED).",
                defaultValue = "CASH_OUTFLOW", nullable = true)
        DebtPaymentCashflowTreatmentDto cashflowTreatment
) {
    public BigDecimal resolvedInterestAmount() {
        return interestAmount == null ? BigDecimal.ZERO : interestAmount;
    }
}
