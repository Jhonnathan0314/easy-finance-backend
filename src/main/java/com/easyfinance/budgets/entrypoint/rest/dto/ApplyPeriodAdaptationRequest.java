package com.easyfinance.budgets.entrypoint.rest.dto;

import jakarta.validation.constraints.NotBlank;

public record ApplyPeriodAdaptationRequest(@NotBlank String planHash) {
}
