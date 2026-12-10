package com.easyfinance.debts.entrypoint.rest.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Schema(description = "Server-computed preview. Confirm with the same previewFingerprint; any change in the records makes it stale (409).")
public record ReconciliationPreviewResponseDto(
        Long accountId,
        Long debtId,
        @Schema(nullable = true) Long paymentId,
        Long expenseId,
        PaymentSummaryDto payment,
        ReconciliationExpenseDto expense,
        boolean eligible,
        List<String> blockingReasons,
        ReconciliationDifferencesDto differences,
        @Schema(description = "Values: AMOUNT, DATE, MONTH_DIFFERENT, PARTICIPANT, PAYMENT_METHOD.")
        List<String> requiredAcknowledgements,
        List<ReconciliationDifferenceTreatmentDto> allowedTreatments,
        boolean treatmentRequired,
        @Schema(nullable = true) ReconciliationDifferenceTreatmentDto differenceTreatment,
        ReconciliationAmountsDto amounts,
        ImpactDto impact,
        String previewFingerprint
) {
    public record PaymentSummaryDto(
            BigDecimal amount,
            BigDecimal capitalAmount,
            BigDecimal interestAmount,
            LocalDate paymentDate,
            Long participantId,
            String status,
            String cashflowTreatment,
            boolean hasGeneratedExpense
    ) {
    }

    public record PeriodImpactDto(String period, BigDecimal cashBefore, BigDecimal cashAfter, BigDecimal conceptualBefore, BigDecimal conceptualAfter) {
    }

    public record RangeImpactDto(BigDecimal cashBefore, BigDecimal cashAfter, BigDecimal conceptualBefore, BigDecimal conceptualAfter) {
    }

    public record BudgetImpactDto(boolean changes, BigDecimal executionAmount, Long categoryId, Long participantId, String period, String note) {
    }

    public record ImpactDto(
            List<PeriodImpactDto> periods,
            RangeImpactDto range,
            LocalDate paymentCashDate,
            @Schema(nullable = true) LocalDate excessCashDate,
            String expensePeriod,
            String paymentPeriod,
            BudgetImpactDto budget
    ) {
    }
}
