package com.easyfinance.income.entrypoint.rest.dto;

import jakarta.validation.constraints.NotNull;

public record AssignIncomePeriodRequest(@NotNull FinancialPeriodDto financialPeriod) {
}
