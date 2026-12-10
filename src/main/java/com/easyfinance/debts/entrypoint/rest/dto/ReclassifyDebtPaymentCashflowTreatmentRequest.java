package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record ReclassifyDebtPaymentCashflowTreatmentRequest(
        @Schema(description = "New cash-flow treatment. ALREADY_WITHHELD is rejected (422) when the payment has an active associated expense.",
                allowableValues = {"CASH_OUTFLOW", "ALREADY_WITHHELD"})
        @NotNull DebtPaymentCashflowTreatmentDto cashflowTreatment,
        @Schema(description = "Reason for the change. Trimmed; must have 5 to 500 characters (422 DEBT_PAYMENT_CASHFLOW_REASON_INVALID otherwise).",
                minLength = 5, maxLength = 500)
        String reason
) {
}
