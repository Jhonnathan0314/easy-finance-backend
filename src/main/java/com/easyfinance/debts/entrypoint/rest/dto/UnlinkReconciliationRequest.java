package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

@Schema(description = "Unlinks the reconciliation the user reviewed. expenseId and reconciledAt identify that link; if the current one differs the request is rejected with 409 RECONCILIATION_LINK_STALE.")
public record UnlinkReconciliationRequest(
        @Schema(description = "Mandatory reason, trimmed, 5 to 500 characters.", minLength = 5, maxLength = 500)
        @Size(max = 600) String reason,
        @NotNull Long expenseId,
        @NotNull @Schema(description = "reconciledAt of the reviewed link, as returned by the reconciliation.") Instant reconciledAt
) {
}
