package com.easyfinance.expenses.domain.model;

/**
 * @param state derived financial state
 * @param debt debt facts, null when the purchase has no associated debt
 * @param consistent false when the facts contradict the domain invariants (state is then REQUIRES_REVIEW)
 */
public record InstallmentFinancialAssessment(
        InstallmentFinancialState state,
        InstallmentDebtFacts debt,
        boolean consistent
) {
}
