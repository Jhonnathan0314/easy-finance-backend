package com.easyfinance.liquidity.entrypoint.rest.dto;

import com.easyfinance.liquidity.domain.FinancialAccountKind;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Request bodies of the liquidity module (EF-08). */
public final class LiquidityRequests {

    private LiquidityRequests() {
    }

    public record CreateFinancialAccountRequest(@NotBlank @Size(max = 120) String name, @NotNull FinancialAccountKind kind, Long ownerParticipantId) {
    }

    public record UpdateFinancialAccountRequest(@Size(max = 120) String name, Long ownerParticipantId, Boolean clearOwner, String status) {
    }

    public record OpeningBalanceRequest(@NotNull LocalDate balanceDate, @NotNull BigDecimal amount, @Size(max = 500) String note, @NotBlank @Size(min = 8, max = 100) String idempotencyKey) {
    }

    /** financialAccountId null removes the link as of today; effectiveFrom null = today (an earlier date is explicit and audited as backdated). */
    public record PaymentMethodLinkRequest(Long financialAccountId, LocalDate effectiveFrom) {
    }

    public record CreateTransferRequest(@NotNull Long fromFinancialAccountId, @NotNull Long toFinancialAccountId, @NotNull @DecimalMin("0.01") BigDecimal amount, @NotNull LocalDate transferDate,
                                        @Size(max = 500) String description, @NotBlank @Size(min = 8, max = 100) String idempotencyKey) {
    }

    public record CancelRequest(@NotBlank @Size(max = 500) String reason) {
    }

    public record ReconciliationPreviewRequest(@NotNull LocalDate asOfDate, @NotNull BigDecimal declaredBalance) {
    }

    public record CreateReconciliationRequest(@NotNull LocalDate asOfDate, @NotNull BigDecimal declaredBalance, @NotBlank @Size(min = 8, max = 100) String idempotencyKey,
                                              @NotBlank @Size(max = 64) String planHash) {
    }

    public record ExplainReconciliationRequest(@NotBlank String causeCode, @NotBlank @Size(max = 1000) String note) {
    }

    public record CancelReconciliationRequest(@Size(max = 500) String reason) {
    }
}
