package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.command.ReconcileDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.command.ReconcileExpenseRequestData;
import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.UnlinkDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.debts.entrypoint.rest.dto.DebtPaymentReconciliationResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconcileExpenseRequestDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationCandidatesResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationDuplicateCheckResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationPreviewResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.DebtPaymentTypeDto;
import com.easyfinance.debts.entrypoint.rest.mapper.DebtPaymentReconciliationRestMapper;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationDifferenceTreatmentDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationPreviewRequestDto;
import com.easyfinance.debts.entrypoint.rest.dto.UnlinkReconciliationRequest;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashSet;

/** EF-03 endpoints. Requests and responses use REST DTOs mapped by {@link DebtPaymentReconciliationRestMapper}. */
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/debts/{debtId}/payments")
public class DebtPaymentReconciliationController {

    private final DebtPaymentReconciliationPort reconciliationPort;

    public DebtPaymentReconciliationController(DebtPaymentReconciliationPort reconciliationPort) {
        this.reconciliationPort = reconciliationPort;
    }

    @GetMapping("/{paymentId}/reconciliation-candidates")
    public ReconciliationCandidatesResponseDto candidates(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @PathVariable Long paymentId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to
    ) {
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.findCandidates(accountId, debtId, paymentId, from, to));
    }

    @GetMapping("/reconciliation-candidates")
    public ReconciliationCandidatesResponseDto candidatesForProposedPayment(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @RequestParam LocalDate paymentDate,
            @RequestParam BigDecimal capitalAmount,
            @RequestParam(required = false) BigDecimal interestAmount,
            @RequestParam(required = false) DebtPaymentTypeDto paymentType,
            @RequestParam(required = false) Long participantId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to
    ) {
        var proposed = new ReconciliationPreviewCommand.ProposedPayment(
                paymentType == null ? null : DebtPaymentType.valueOf(paymentType.name()),
                cop(capitalAmount), cop(interestAmount == null ? BigDecimal.ZERO : interestAmount), paymentDate, participantId);
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.findCandidatesForProposedPayment(accountId, debtId, proposed, from, to));
    }

    @PostMapping("/{paymentId}/reconciliation-preview")
    public ReconciliationPreviewResponseDto previewForPayment(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @PathVariable Long paymentId,
            @Valid @RequestBody ReconciliationPreviewRequestDto request
    ) {
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.preview(new ReconciliationPreviewCommand(
                accountId, debtId, paymentId, request.expenseId(), toTreatment(request.differenceTreatment()), null)));
    }

    @PostMapping("/reconciliation-preview")
    public ReconciliationPreviewResponseDto previewForProposedPayment(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @Valid @RequestBody ReconciliationPreviewRequestDto request
    ) {
        var proposed = request.proposedPayment();
        if (proposed == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_PROPOSED_PAYMENT_REQUIRED", "A proposed payment is required.");
        }
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.preview(new ReconciliationPreviewCommand(
                accountId, debtId, null, request.expenseId(), toTreatment(request.differenceTreatment()),
                new ReconciliationPreviewCommand.ProposedPayment(
                        proposed.paymentType() == null ? null : DebtPaymentType.valueOf(proposed.paymentType().name()),
                        cop(proposed.capitalAmount()),
                        cop(proposed.interestAmount() == null ? BigDecimal.ZERO : proposed.interestAmount()),
                        proposed.paymentDate(),
                        proposed.participantId()
                ))));
    }

    @GetMapping("/duplicate-check")
    public ReconciliationDuplicateCheckResponseDto duplicateCheck(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @RequestParam LocalDate paymentDate,
            @RequestParam BigDecimal amount
    ) {
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.duplicateCheck(accountId, debtId, paymentDate, amount));
    }

    @PutMapping("/{paymentId}/reconciled-expense")
    public DebtPaymentReconciliationResponseDto reconcile(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @PathVariable Long paymentId,
            @Valid @RequestBody ReconcileExpenseRequestDto request
    ) {
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.reconcile(new ReconcileDebtPaymentExpenseCommand(accountId, debtId, paymentId, toData(request))));
    }

    @GetMapping("/{paymentId}/reconciled-expense")
    public DebtPaymentReconciliationResponseDto get(@PathVariable Long accountId, @PathVariable Long debtId, @PathVariable Long paymentId) {
        return DebtPaymentReconciliationRestMapper.toDto(reconciliationPort.getReconciliation(accountId, debtId, paymentId));
    }

    @PostMapping("/{paymentId}/reconciled-expense/unlink")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlink(
            @PathVariable Long accountId,
            @PathVariable Long debtId,
            @PathVariable Long paymentId,
            @Valid @RequestBody UnlinkReconciliationRequest request
    ) {
        reconciliationPort.unlink(new UnlinkDebtPaymentExpenseCommand(accountId, debtId, paymentId, request.reason(), request.expenseId(), request.reconciledAt()));
    }

    public static ReconcileExpenseRequestData toData(ReconcileExpenseRequestDto request) {
        return new ReconcileExpenseRequestData(
                request.expenseId(),
                request.reason(),
                toTreatment(request.differenceTreatment()),
                request.acknowledgedDifferences() == null ? new LinkedHashSet<>() : new LinkedHashSet<>(request.acknowledgedDifferences()),
                request.previewFingerprint()
        );
    }

    private static ReconciliationDifferenceTreatment toTreatment(ReconciliationDifferenceTreatmentDto dto) {
        return dto == null ? null : ReconciliationDifferenceTreatment.valueOf(dto.name());
    }

    private static Money cop(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_AMOUNT_INVALID", "Debt payment amounts cannot be negative.");
        }
        return Money.nonNegative(amount, CurrencyCode.COP);
    }
}
