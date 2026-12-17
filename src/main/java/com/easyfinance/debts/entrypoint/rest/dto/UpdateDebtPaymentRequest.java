package com.easyfinance.debts.entrypoint.rest.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record UpdateDebtPaymentRequest(
        @NotNull DebtPaymentTypeDto paymentType,
        @NotNull @DecimalMin(value = "0.00") BigDecimal capitalAmount,
        @DecimalMin(value = "0.00") BigDecimal interestAmount,
        @NotNull LocalDate paymentDate,
        @Size(max = 1000) String notes,
        Long paymentMethodId,
        @Size(max = 500) String expenseDescription,
        String paymentMethodAction
) {
    public UpdateDebtPaymentRequest(DebtPaymentTypeDto paymentType, BigDecimal capitalAmount, BigDecimal interestAmount,
                                    LocalDate paymentDate, String notes) {
        this(paymentType, capitalAmount, interestAmount, paymentDate, notes, null, null, null);
    }

    public BigDecimal resolvedInterestAmount() {
        return interestAmount == null ? BigDecimal.ZERO : interestAmount;
    }
}
