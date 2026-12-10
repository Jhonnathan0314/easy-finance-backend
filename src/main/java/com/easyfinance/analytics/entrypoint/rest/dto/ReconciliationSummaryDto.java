package com.easyfinance.analytics.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = """
        Informational figures about expense/debt-payment reconciliations (EF-03). Every value is >= 0 and has one meaning; they are NOT \
        necessarily additive: recordDifferenceAmount is already part of cashDuplicateRemovedAmount under PAYMENT_ONLY and must not be added again. \
        All zero when the period has no reconciliations. Expense-based fields are attributed to the expense date and filtered by the attributes \
        (participant, category, payment method) of the original expense; paymentAboveExpenseAmount to the payment date and the payment's attributes.""")
public record ReconciliationSummaryDto(
        @Schema(description = "Sum of E (amount of each reconciled original expense). Expense date; expense attributes.")
        BigDecimal reconciledExpensesAmount,
        @Schema(description = "Sum of E - excess: the part of the reconciled expense no longer counted as a separate cash outflow (PAYMENT_ONLY: E; PAYMENT_PLUS_EXCESS: E - (E-P) = P when E>P). Expense date; expense attributes.")
        BigDecimal cashDuplicateRemovedAmount,
        @Schema(description = "Sum of E - P when E>P and the treatment is PAYMENT_PLUS_EXCESS: the excess really paid, counted in cash on the expense date. Expense date; expense attributes.")
        BigDecimal excessPaidAmount,
        @Schema(description = "Sum of E - P when E>P and the treatment is PAYMENT_ONLY: the difference discarded as a recording difference. It is already inside cashDuplicateRemovedAmount. Expense date; expense attributes.")
        BigDecimal recordDifferenceAmount,
        @Schema(description = "Sum of P - E when P>E: the part of the payment above the expense; it stays in cash and debt service and no expense is created for it. Payment date; payment attributes.")
        BigDecimal paymentAboveExpenseAmount
) {
}
