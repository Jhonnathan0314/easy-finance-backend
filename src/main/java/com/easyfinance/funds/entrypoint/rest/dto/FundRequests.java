package com.easyfinance.funds.entrypoint.rest.dto;

import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.domain.FundingMode;
import com.easyfinance.funds.domain.MovementType;

import java.math.BigDecimal;
import java.time.LocalDate;

public final class FundRequests {

    private FundRequests() {
    }

    public record CreateFundRequest(String name, FundKind kind, FundScope scope, Long ownerParticipantId, Long heldFinancialAccountId, BigDecimal targetAmount, LocalDate targetDate,
                                    DatePrecision targetDatePrecision, BigDecimal expectedAmount, Integer recurrenceMonths, String notes, String idempotencyKey) {
    }

    public record UpdateFundRequest(Long version, String name, String notes, BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, BigDecimal expectedAmount,
                                    Integer recurrenceMonths, Boolean clearTarget, Long cardFinancialAccountId, Boolean clearCardFinancialAccount) {
    }

    public record FundStateChangeRequest(String reason, Boolean confirmReleaseBalance) {
    }

    public record RenewFundRequest(BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, BigDecimal expectedAmount, Integer recurrenceMonths, String reason, String idempotencyKey) {
    }

    public record RegisterFundMovementRequest(MovementType movementType, BigDecimal amount, LocalDate movementDate, FundingMode fundingMode, Long transferId, Long expenseId, Long participantId,
                                          String reason, String idempotencyKey, Long cardPaymentTransferId) {
    }

    public record CancelFundMovementRequest(String reason) {
    }
}
