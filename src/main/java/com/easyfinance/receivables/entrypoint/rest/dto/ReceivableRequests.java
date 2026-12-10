package com.easyfinance.receivables.entrypoint.rest.dto;

import com.easyfinance.receivables.application.command.ReceivableCommands.MovementSpec;
import com.easyfinance.receivables.application.command.ReceivableCommands.TermsSpec;
import com.easyfinance.receivables.domain.CashEffect;
import com.easyfinance.receivables.domain.CashReferenceKind;
import com.easyfinance.receivables.domain.CashNoneReason;
import com.easyfinance.receivables.domain.CounterpartyRelationship;
import com.easyfinance.receivables.domain.DatePrecision;
import com.easyfinance.receivables.domain.InterestPolicy;
import com.easyfinance.receivables.domain.MovementType;
import com.easyfinance.receivables.domain.Periodicity;
import com.easyfinance.receivables.domain.PriorRecoveryEvidence;
import com.easyfinance.receivables.domain.ScheduleKind;
import com.easyfinance.receivables.domain.TermsScope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Request bodies of the receivables API. Business validation lives in the use cases; here only shape and size. */
public final class ReceivableRequests {

    private ReceivableRequests() {
    }

    public record CounterpartyRequest(
            @NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotBlank @Size(max = 150) String name,
            CounterpartyRelationship relationship, @Size(max = 1000) String notes) {
    }

    public record CounterpartyPatchRequest(@Size(max = 150) String name, CounterpartyRelationship relationship, @Size(max = 1000) String notes) {
    }

    public record KeyRequest(@NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey) {
    }

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotBlank @Size(max = 500) String reason) {
    }

    public record MovementBody(
            @NotNull MovementType type,
            @Digits(integer = 12, fraction = 2) @Schema(description = "Capital en COP, max 2 decimales") BigDecimal capitalAmount,
            @Digits(integer = 12, fraction = 2) @Schema(description = "Interes efectivamente recibido (solo COLLECTION); 0 permitido") BigDecimal interestAmount,
            @Schema(description = "Fecha; MONTH se normaliza al dia 1, YEAR al 1 de enero, UNKNOWN sin fecha", nullable = true) LocalDate date, @NotNull DatePrecision datePrecision, @Schema(description = "Obligatorio en DISBURSEMENT/COLLECTION; CASH_* exige fecha EXACT, medio de pago y participante; NONE exige cashNoneReason") CashEffect cashEffect, CashNoneReason cashNoneReason,
            Long paymentMethodId, Long participantId, @Size(max = 1000) String notes,
            @Schema(description = "Solo con ALREADY_RECORDED_ELSEWHERE: EF_EXPENSE/EF_INCOME (cashReferenceId, se verifica que exista en la cuenta) o EXTERNAL_DOCUMENT (cashReferenceText 5-200, no verificable)") CashReferenceKind cashReferenceKind, Long cashReferenceId, @Size(max = 200) String cashReferenceText) {
        public MovementSpec toSpec() {
            return new MovementSpec(type, capitalAmount, interestAmount, date, datePrecision, cashEffect, cashNoneReason, paymentMethodId, participantId, notes,
                    cashReferenceKind, cashReferenceId, cashReferenceText);
        }
    }

    public record TermsBody(
            @NotNull TermsScope scope, @NotNull ScheduleKind scheduleKind, Integer agreedInstallmentCount,
            @Digits(integer = 12, fraction = 2) BigDecimal installmentAmount, Periodicity periodicity, @NotNull InterestPolicy interestPolicy,
            @Digits(integer = 1, fraction = 6) BigDecimal statedPeriodicRate, LocalDate effectiveDate, @NotNull DatePrecision effectivePrecision,
            @NotBlank @Size(max = 500) String reason, @Size(max = 1000) String notes, Long replacesVersionId) {
        public TermsSpec toSpec() {
            return new TermsSpec(scope, scheduleKind, agreedInstallmentCount, installmentAmount, periodicity, interestPolicy, statedPeriodicRate,
                    effectiveDate, effectivePrecision, reason, notes, replacesVersionId);
        }
    }

    public record CreateReceivableRequest(
            @NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotNull Long counterpartyId, @NotNull Long ownerParticipantId,
            @NotBlank @Size(max = 150) String name, @Size(max = 500) String description, @Size(max = 1000) String notes,
            @Digits(integer = 12, fraction = 2) BigDecimal reportedOriginalPrincipal, PriorRecoveryEvidence priorRecoveryEvidence,
            LocalDate originatedDate, @NotNull DatePrecision originatedPrecision, @NotNull @Valid MovementBody origin, @Valid TermsBody initialTerms) {
    }

    public record UpdateReceivableRequest(
            @Size(max = 150) String name, @Size(max = 500) String description, @Size(max = 1000) String notes,
            @Digits(integer = 12, fraction = 2) BigDecimal reportedOriginalPrincipal, Boolean clearReportedOriginalPrincipal,
            PriorRecoveryEvidence priorRecoveryEvidence) {
    }

    /** previewHash is optional; when sent, it must match the current preview of the same content. */
    public record RegisterMovementRequest(@NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotNull @Valid MovementBody movement, @Schema(description = "Hash de la vista previa; si el estado cambio, 409 RECEIVABLE_PREVIEW_STALE. No autoriza nada.", nullable = true) String previewHash) {
    }

    public record ReplaceMovementRequest(
            @NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotNull @Valid MovementBody movement,
            @NotBlank @Size(max = 500) String reason, @Schema(description = "Hash de la vista previa; si el estado cambio, 409 RECEIVABLE_PREVIEW_STALE. No autoriza nada.", nullable = true) String previewHash) {
    }

    public record PreviewRequest(@NotNull @Valid MovementBody movement, @Size(max = 500) String reason) {
    }

    public record RegisterTermsRequest(@NotBlank @Size(min = 8, max = 100) @Schema(description = "Clave de idempotencia (8-100), unica por cuenta y operacion", example = "3f2b9c1e-7a54-4c1d-9a0e-1b2c3d4e5f60") String idempotencyKey, @NotNull @Valid TermsBody terms) {
    }
}
