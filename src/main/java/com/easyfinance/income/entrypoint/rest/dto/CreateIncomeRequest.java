package com.easyfinance.income.entrypoint.rest.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

public record CreateIncomeRequest(
        @NotNull Long categoryId,
        Long participantId,
        @NotBlank String description,
        @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
        @NotNull LocalDate incomeDate,
        Long financialAccountId,
        FinancialPeriodDto financialPeriod
) {

    public CreateIncomeRequest(Long categoryId, Long participantId, String description, BigDecimal amount, LocalDate incomeDate) {
        this(categoryId, participantId, description, amount, incomeDate, null, null);
    }

    public CreateIncomeRequest(Long categoryId, Long participantId, String description, BigDecimal amount, LocalDate incomeDate, Long financialAccountId) {
        this(categoryId, participantId, description, amount, incomeDate, financialAccountId, null);
    }
}
