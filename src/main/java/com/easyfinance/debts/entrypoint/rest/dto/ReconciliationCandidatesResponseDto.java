package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "Possible matches for the user to review. A candidate is never a confirmed duplicate and nothing is linked automatically.")
public record ReconciliationCandidatesResponseDto(
        List<String> paymentBlockingReasons,
        LocalDate from,
        LocalDate to,
        List<CandidateDto> candidates
) {
    public record CandidateDto(
            ReconciliationExpenseDto expense,
            boolean eligible,
            List<String> blockingReasons,
            BigDecimal amountDifference,
            long daysDifference,
            boolean monthDifferent,
            boolean sameParticipant,
            @Schema(nullable = true, description = "true/false when comparable; null when the payment has no generated expense and its payment method is unknown (NOT a confirmed difference).") Boolean samePaymentMethod
    ) {
    }
}
