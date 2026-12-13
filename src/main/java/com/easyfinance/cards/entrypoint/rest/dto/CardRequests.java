package com.easyfinance.cards.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class CardRequests {

    private CardRequests() {
    }

    public record CreateTermsRequest(LocalDate effectiveFrom, BigDecimal creditLimit, String cutRule, Integer cutDay, String dueRule, Integer dueDays, Integer dueDay, BigDecimal eaRate, BigDecimal monthlyRate,
                                     BigDecimal defaultRate, String note, String idempotencyKey) {
    }

    public record SetOpeningCompositionRequest(BigDecimal declaredTotal, String note, String idempotencyKey) {
    }

    public record DeclareStatementRequest(LocalDate periodStart, LocalDate cutDate, LocalDate dueDate, BigDecimal previousBalance, BigDecimal purchases, BigDecimal installments, BigDecimal interest,
                                          BigDecimal fees, BigDecimal otherCharges, BigDecimal credits, BigDecimal payments, BigDecimal statementTotal, BigDecimal paymentTotal, BigDecimal minimumPayment,
                                          BigDecimal declaredCreditLimit, BigDecimal declaredUsed, BigDecimal declaredAvailable, String sourceRef, String reason, String idempotencyKey) {
    }

    public record CancelRequest(String reason) {
    }

    public record CreateMovementRequest(String kind, String recordingMode, BigDecimal amount, LocalDate movementDate, Long expenseId, String reversedKind, String description, String idempotencyKey) {
    }

    public record CauseRequest(String component, String causeCode, BigDecimal explainedAmount, String note) {
    }

    public record RegisterReconciliationRequest(List<CauseRequest> causes, String note, String idempotencyKey) {
    }
}
