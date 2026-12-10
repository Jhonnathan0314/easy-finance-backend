package com.easyfinance.debts.application.response;

import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ReconciliationPreviewResponse(
        Long accountId,
        Long debtId,
        Long paymentId,
        Long expenseId,
        PaymentSummary payment,
        ExpenseResponse expense,
        boolean eligible,
        List<String> blockingReasons,
        ReconciliationDifferencesResponse differences,
        List<String> requiredAcknowledgements,
        List<String> allowedTreatments,
        boolean treatmentRequired,
        String differenceTreatment,
        ReconciliationAmountsResponse amounts,
        Impact impact,
        String previewFingerprint
) {
    public record PaymentSummary(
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

    public record PeriodImpact(
            String period,
            BigDecimal cashBefore,
            BigDecimal cashAfter,
            BigDecimal conceptualBefore,
            BigDecimal conceptualAfter
    ) {
    }

    public record RangeImpact(
            BigDecimal cashBefore,
            BigDecimal cashAfter,
            BigDecimal conceptualBefore,
            BigDecimal conceptualAfter
    ) {
    }

    public record BudgetImpact(
            boolean changes,
            BigDecimal executionAmount,
            Long categoryId,
            Long participantId,
            String period,
            String note
    ) {
    }

    public record Impact(
            List<PeriodImpact> periods,
            RangeImpact range,
            LocalDate paymentCashDate,
            LocalDate excessCashDate,
            String expensePeriod,
            String paymentPeriod,
            BudgetImpact budget
    ) {
    }
}
