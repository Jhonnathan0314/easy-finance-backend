package com.easyfinance.assets.entrypoint.rest.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Request bodies of EF-12. Every write carries an idempotencyKey (8-100 characters). Dates are exact (yyyy-MM-dd). */
public final class AssetRequests {

    private AssetRequests() {
    }

    public record CreateAssetRequest(String name, String kind, String scope, Long ownerParticipantId, LocalDate acquisitionDate, String acquisitionDatePrecision, BigDecimal declaredAcquisitionCost,
                                     BigDecimal ownershipPercent, LocalDate ownershipEffectiveFrom, String notes, String idempotencyKey) {
    }

    public record UpdateAssetRequest(Long version, String name, String notes, LocalDate acquisitionDate, String acquisitionDatePrecision, BigDecimal declaredAcquisitionCost) {
    }

    public record AssetStateChangeRequest(Long version) {
    }

    public record AssetReasonRequest(String reason) {
    }

    public record ValuationRequest(LocalDate valuationDate, BigDecimal amount, String method, String sourceNote, String reason, String idempotencyKey) {
    }

    public record OwnershipRequest(LocalDate effectiveFrom, BigDecimal percent, String reason, String idempotencyKey) {
    }

    public record DebtLinkRequest(Long debtId, BigDecimal allocationPercent, String reason, String idempotencyKey) {
    }

    public record CapitalizationRequest(String treatment, Long expenseId, BigDecimal amount, String reason, String idempotencyKey) {
    }

    public record DisposalIncomeRequest(Long incomeId, BigDecimal amount) {
    }

    public record DisposalRequest(LocalDate disposalDate, BigDecimal disposedPercent, List<DisposalIncomeRequest> incomes, String notes, String idempotencyKey) {
    }
}
