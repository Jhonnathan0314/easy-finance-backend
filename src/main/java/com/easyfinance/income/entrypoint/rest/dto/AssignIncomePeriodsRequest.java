package com.easyfinance.income.entrypoint.rest.dto;

import jakarta.validation.constraints.NotNull;

import java.util.List;

public record AssignIncomePeriodsRequest(@NotNull List<Long> incomeIds, @NotNull FinancialPeriodDto financialPeriod) {
}
