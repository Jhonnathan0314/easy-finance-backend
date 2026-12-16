package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record CreateManualDebtRequest(
        @NotBlank @Size(max = 150) String name,
        Long participantId,
        @Size(max = 500) String description,
        @NotNull @DecimalMin(value = "0.01") BigDecimal totalAmount,
        @Min(1) Integer installmentCount,
        @DecimalMin(value = "0.01") BigDecimal installmentAmount,
        @NotNull LocalDate startDate,
        LocalDate dueDate,
        @Size(max = 1000) String notes,
        @Schema(allowableValues = {"STANDARD", "INTEREST_ONLY"}, description = "Defaults to STANDARD (current behaviour).")
        String repaymentMode,
        @Schema(description = "Required for INTEREST_ONLY: fraction per period, 0 < rate <= 1 (1 % = 0.01).")
        BigDecimal periodicInterestRate,
        @Schema(allowableValues = {"MONTHLY"}, description = "Defaults to MONTHLY for INTEREST_ONLY.")
        String interestPeriod,
        @Schema(description = "Optional original date of the loan (may be unknown).")
        LocalDate originatedOn,
        @Schema(description = "INTEREST_ONLY: optional date of the initial disbursement (not startDate).")
        LocalDate initialPrincipalDate,
        @Schema(allowableValues = {"EXACT", "APPROXIMATE", "UNKNOWN"}, description = "Precision of initialPrincipalDate. Defaults to UNKNOWN.")
        String initialPrincipalDatePrecision,
        @Schema(description = "Whether future scheduled instalments or periodic interest should appear in budgets.")
        Boolean includeInBudget,
        Long budgetCategoryId
) {
    public CreateManualDebtRequest(
            String name, Long participantId, String description, BigDecimal totalAmount, Integer installmentCount,
            BigDecimal installmentAmount, LocalDate startDate, LocalDate dueDate, String notes
    ) {
        this(name, participantId, description, totalAmount, installmentCount, installmentAmount, startDate, dueDate, notes,
                null, null, null, null, null, null, false, null);
    }
}
