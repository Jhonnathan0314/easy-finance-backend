package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

@Schema(description = "Informational only: possible matches never prove a duplicate and never block a payment.")
public record ReconciliationDuplicateCheckResponseDto(List<PossibleMatchDto> possibleMatches) {
    public record PossibleMatchDto(ReconciliationExpenseDto expense, long daysDifference, BigDecimal amountDifference) {
    }
}
