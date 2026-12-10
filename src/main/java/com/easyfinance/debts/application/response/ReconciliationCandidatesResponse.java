package com.easyfinance.debts.application.response;

import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ReconciliationCandidatesResponse(
        List<String> paymentBlockingReasons,
        LocalDate from,
        LocalDate to,
        List<Candidate> candidates
) {
    /** A candidate is only a possible match for the user to review, never a confirmed duplicate. */
    public record Candidate(
            ExpenseResponse expense,
            boolean eligible,
            List<String> blockingReasons,
            BigDecimal amountDifference,
            long daysDifference,
            boolean monthDifferent,
            boolean sameParticipant,
            Boolean samePaymentMethod /* null: not comparable (the payment has no generated expense, so its payment method is unknown) */
    ) {
    }
}
