package com.easyfinance.debts.application.response;

import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.math.BigDecimal;
import java.util.List;

/** Informational only: possible matches are never proof of duplication and never block a payment. */
public record ReconciliationDuplicateCheckResponse(List<PossibleMatch> possibleMatches) {

    public record PossibleMatch(ExpenseResponse expense, long daysDifference, BigDecimal amountDifference) {
    }
}
