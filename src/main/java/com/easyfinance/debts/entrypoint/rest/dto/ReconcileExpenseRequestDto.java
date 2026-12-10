package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

@Schema(description = "Explicit decision to reconcile an existing expense with a debt payment (EF-03). Reconciling never deletes or edits any record and never changes the debt balance.")
public record ReconcileExpenseRequestDto(
        @NotNull Long expenseId,
        @Schema(description = "Mandatory reason, trimmed, 5 to 500 characters.", minLength = 5, maxLength = 500)
        @Size(max = 600) String reason,
        @Schema(description = "Required when the expense and the payment amounts differ; omitted when equal. PAYMENT_PLUS_EXCESS is only valid when the expense is greater than the payment.", nullable = true)
        ReconciliationDifferenceTreatmentDto differenceTreatment,
        @Schema(description = "Must equal exactly the differences calculated by the server: AMOUNT, DATE, MONTH_DIFFERENT, PARTICIPANT, PAYMENT_METHOD.")
        List<String> acknowledgedDifferences,
        @Schema(description = "previewFingerprint returned by the last preview. A stale value yields 409 RECONCILIATION_PREVIEW_STALE.")
        @NotNull String previewFingerprint
) {
}
