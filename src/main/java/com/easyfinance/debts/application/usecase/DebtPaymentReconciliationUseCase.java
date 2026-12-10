package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAccess;
import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.accounts.application.service.AssignedParticipantValidator;
import com.easyfinance.accounts.domain.model.AccountParticipantRole;
import com.easyfinance.budgets.application.port.in.BudgetDebtImpactPort;
import com.easyfinance.debts.application.command.ReconcileDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.command.ReconcileExpenseRequestData;
import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.UnlinkDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
import com.easyfinance.debts.application.port.in.ReconcileNewDebtPaymentPort;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.response.DebtPaymentReconciliationResponse;
import com.easyfinance.debts.application.response.ReconciliationAmountsResponse;
import com.easyfinance.debts.application.response.ReconciliationCandidatesResponse;
import com.easyfinance.debts.application.response.ReconciliationDifferencesResponse;
import com.easyfinance.debts.application.response.ReconciliationDuplicateCheckResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPayment;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentStatus;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.DebtSourceType;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.debts.domain.model.ReconciliationAmounts;
import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.expenses.application.response.ExpenseReconciliationCandidate;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.ForbiddenOperationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * EF-03: reconciles an existing expense with an existing debt payment that represent the same economic operation.
 *
 * <p>Lock order is always debt row first, expense row second. Every write also takes the debt lock, so link, unlink,
 * payment edit/cancel, debt cancel and the EF-02 reclassification are serialized. The audit event is written in the
 * same transaction: if it fails, everything (including a newly registered payment) is rolled back.
 */
@Service
public class DebtPaymentReconciliationUseCase implements DebtPaymentReconciliationPort, ReconcileNewDebtPaymentPort {

    public static final String EVENT_RECONCILED = "DEBT_PAYMENT_EXPENSE_RECONCILED";
    public static final String EVENT_REVERTED = "DEBT_PAYMENT_EXPENSE_RECONCILIATION_REVERTED";
    static final int MIN_REASON_LENGTH = 5;
    static final int MAX_REASON_LENGTH = 500;
    static final int DEFAULT_WINDOW_DAYS = 10;
    static final int MAX_RANGE_DAYS = 400;
    static final int DUPLICATE_CHECK_MAX_RESULTS = 10;
    static final String FINGERPRINT_VERSION = "v1";

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final AssignedParticipantValidator assignedParticipantValidator;
    private final DebtRepositoryPort debtRepository;
    private final DebtPaymentRepositoryPort paymentRepository;
    private final BudgetDebtImpactPort budgetDebtImpactPort;
    private final ExpenseReconciliationPort expensePort;
    private final AuditEventPort auditEventPort;

    public DebtPaymentReconciliationUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AssignedParticipantValidator assignedParticipantValidator,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            BudgetDebtImpactPort budgetDebtImpactPort,
            ExpenseReconciliationPort expensePort,
            AuditEventPort auditEventPort
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.assignedParticipantValidator = assignedParticipantValidator;
        this.debtRepository = debtRepository;
        this.paymentRepository = paymentRepository;
        this.budgetDebtImpactPort = budgetDebtImpactPort;
        this.expensePort = expensePort;
        this.auditEventPort = auditEventPort;
    }

    // ------------------------------------------------------------------ queries

    @Override
    @Transactional(readOnly = true)
    public ReconciliationCandidatesResponse findCandidates(Long accountId, Long debtId, Long paymentId, LocalDate from, LocalDate to) {
        accountAuthorizationService.requireActiveMember(accountId, currentUser().participantId());
        Debt debt = findDebt(accountId, debtId);
        DebtPayment payment = findPayment(accountId, debtId, paymentId);
        Optional<ExpenseResponse> existing = expensePort.findByPayment(accountId, paymentId);
        return candidatesFor(accountId, debt, PaymentView.of(payment), existing, expensePort.findGeneratedByPayment(accountId, paymentId), from, to);
    }

    @Override
    @Transactional(readOnly = true)
    public ReconciliationCandidatesResponse findCandidatesForProposedPayment(
            Long accountId, Long debtId, ReconciliationPreviewCommand.ProposedPayment proposed, LocalDate from, LocalDate to) {
        AccountAccess access = accountAuthorizationService.requireActiveMember(accountId, currentUser().participantId());
        Debt debt = findDebt(accountId, debtId);
        PaymentView view = proposedPayment(new ReconciliationPreviewCommand(accountId, debtId, null, null, null, proposed), access);
        return candidatesFor(accountId, debt, view, Optional.empty(), Optional.empty(), from, to);
    }

    /** Single eligibility service for persisted and not-yet-persisted payments: the window is only the initial search. */
    private ReconciliationCandidatesResponse candidatesFor(
            Long accountId, Debt debt, PaymentView view, Optional<ExpenseResponse> existing, Optional<ExpenseResponse> generated, LocalDate from, LocalDate to) {
        LocalDate effectiveFrom = from == null ? view.date().minusDays(DEFAULT_WINDOW_DAYS) : from;
        LocalDate effectiveTo = to == null ? view.date().plusDays(DEFAULT_WINDOW_DAYS) : to;
        if (effectiveTo.isBefore(effectiveFrom) || ChronoUnit.DAYS.between(effectiveFrom, effectiveTo) > MAX_RANGE_DAYS) {
            throw new BusinessRuleViolationException("RECONCILIATION_CANDIDATE_RANGE_INVALID", "The candidate date range is invalid or too large.");
        }
        List<String> paymentReasons = paymentLevelReasons(debt, view, existing, null);
        List<ReconciliationCandidatesResponse.Candidate> candidates = expensePort.findCandidates(accountId, effectiveFrom, effectiveTo).stream()
                .map(candidate -> toCandidate(candidate, view, generated))
                .sorted(Comparator
                        .comparingLong((ReconciliationCandidatesResponse.Candidate c) -> Math.abs(c.daysDifference()))
                        .thenComparing(c -> c.amountDifference().abs())
                        .thenComparing(c -> c.expense().id()))
                .toList();
        return new ReconciliationCandidatesResponse(paymentReasons, effectiveFrom, effectiveTo, candidates);
    }

    @Override
    @Transactional(readOnly = true)
    public ReconciliationPreviewResponse preview(ReconciliationPreviewCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMember(command.accountId(), user.participantId());
        Debt debt = findDebt(command.accountId(), command.debtId());
        PaymentView payment;
        Optional<ExpenseResponse> existing = Optional.empty();
        Optional<ExpenseResponse> generated = Optional.empty();
        if (command.paymentId() != null) {
            payment = PaymentView.of(findPayment(command.accountId(), command.debtId(), command.paymentId()));
            existing = expensePort.findByPayment(command.accountId(), command.paymentId());
            generated = expensePort.findGeneratedByPayment(command.accountId(), command.paymentId());
        } else {
            payment = proposedPayment(command, access);
        }
        ExpenseReconciliationCandidate candidate = expensePort.inspect(command.accountId(), command.expenseId());
        Evaluation evaluation = evaluate(debt, payment, existing, candidate, generated, command.differenceTreatment(), false);
        return toPreview(command.accountId(), command.debtId(), command.paymentId(), evaluation);
    }

    @Override
    @Transactional(readOnly = true)
    public DebtPaymentReconciliationResponse getReconciliation(Long accountId, Long debtId, Long paymentId) {
        accountAuthorizationService.requireActiveMember(accountId, currentUser().participantId());
        findDebt(accountId, debtId);
        DebtPayment payment = findPayment(accountId, debtId, paymentId);
        ExpenseResponse expense = expensePort.findByPayment(accountId, paymentId)
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_RECONCILIATION_NOT_FOUND", "The debt payment has no reconciled expense."));
        return toReconciliationResponse(accountId, debtId, payment, expense, expensePort.findGeneratedByPayment(accountId, paymentId));
    }

    @Override
    @Transactional(readOnly = true)
    public ReconciliationDuplicateCheckResponse duplicateCheck(Long accountId, Long debtId, LocalDate paymentDate, BigDecimal amount) {
        accountAuthorizationService.requireActiveMember(accountId, currentUser().participantId());
        Debt debt = findDebt(accountId, debtId);
        if (paymentDate == null || amount == null || amount.signum() <= 0) {
            throw new BusinessRuleViolationException("RECONCILIATION_DUPLICATE_CHECK_INVALID", "Payment date and a positive amount are required.");
        }
        if (debtLevelReasons(debt).isEmpty()) {
            BigDecimal normalized = amount.setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal tolerance = normalized.multiply(new BigDecimal("0.10"));
            List<ReconciliationDuplicateCheckResponse.PossibleMatch> matches = expensePort
                    .findCandidates(accountId, paymentDate.minusDays(DEFAULT_WINDOW_DAYS), paymentDate.plusDays(DEFAULT_WINDOW_DAYS)).stream()
                    .filter(candidate -> candidate.blockingReason() == null)
                    .filter(candidate -> candidate.expense().amount().subtract(normalized).abs().compareTo(tolerance) <= 0)
                    .map(candidate -> new ReconciliationDuplicateCheckResponse.PossibleMatch(
                            candidate.expense(),
                            ChronoUnit.DAYS.between(paymentDate, candidate.expense().expenseDate()),
                            candidate.expense().amount().subtract(normalized)))
                    .sorted(Comparator
                            .comparingLong((ReconciliationDuplicateCheckResponse.PossibleMatch m) -> Math.abs(m.daysDifference()))
                            .thenComparing(m -> m.amountDifference().abs()))
                    .limit(DUPLICATE_CHECK_MAX_RESULTS)
                    .toList();
            return new ReconciliationDuplicateCheckResponse(matches);
        }
        return new ReconciliationDuplicateCheckResponse(List.of());
    }

    // ------------------------------------------------------------------ commands

    @Override
    @Transactional
    public DebtPaymentReconciliationResponse reconcile(ReconcileDebtPaymentExpenseCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), user.participantId());
        ReconcileExpenseRequestData data = requireData(command.data());
        String reason = normalizeReason(data.reason());
        // lock order: 1) debt, 2) expense
        Debt debt = lockDebt(command.accountId(), command.debtId());
        DebtPayment payment = findPayment(command.accountId(), command.debtId(), command.paymentId());
        ExpenseReconciliationCandidate candidate = expensePort.lockForReconciliation(command.accountId(), data.expenseId());
        ensureCanMutateExpense(candidate.expense(), access, user.participantId());

        Optional<ExpenseResponse> existing = expensePort.findByPayment(command.accountId(), command.paymentId());
        if (existing.isPresent()) {
            return idempotentOrConflict(command, payment, existing.get(), data);
        }
        ExpenseResponse reconciled = link(user, access, debt, PaymentView.of(payment), candidate, data, reason, "EXISTING_PAYMENT");
        return toReconciliationResponse(command.accountId(), command.debtId(), payment, reconciled, expensePort.findGeneratedByPayment(command.accountId(), command.paymentId()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void validateBeforeRegistration(Debt lockedDebt, ReconcileExpenseRequestData data) {
        ReconcileExpenseRequestData checked = requireData(data);
        normalizeReason(checked.reason());
        List<String> reasons = debtLevelReasons(lockedDebt);
        if (!reasons.isEmpty()) {
            throw new BusinessRuleViolationException(reasons.get(0), "The debt does not allow reconciling expenses.");
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reconcileRegisteredPayment(CurrentUser user, AccountAccess access, Debt lockedDebt, DebtPayment savedPayment, ReconcileExpenseRequestData data) {
        ReconcileExpenseRequestData checked = requireData(data);
        String reason = normalizeReason(checked.reason());
        ExpenseReconciliationCandidate candidate = expensePort.lockForReconciliation(savedPayment.accountId(), checked.expenseId());
        ensureCanMutateExpense(candidate.expense(), access, user.participantId());
        link(user, access, lockedDebt, PaymentView.of(savedPayment), candidate, checked, reason, "REGISTER_PAYMENT");
    }

    @Override
    @Transactional
    public void unlink(UnlinkDebtPaymentExpenseCommand command) {
        CurrentUser user = currentUser();
        AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), user.participantId());
        String reason = normalizeReason(command.reason());
        Debt debt = lockDebt(command.accountId(), command.debtId());
        DebtPayment payment = findPayment(command.accountId(), command.debtId(), command.paymentId());
        ExpenseResponse current = expensePort.findByPayment(command.accountId(), command.paymentId())
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_RECONCILIATION_NOT_FOUND", "The debt payment has no reconciled expense."));
        ExpenseReconciliationCandidate locked = expensePort.lockForReconciliation(command.accountId(), current.id());
        ensureCanMutateExpense(locked.expense(), access, user.participantId());
        if (locked.expense().reconciledDebtPaymentId() == null || !locked.expense().reconciledDebtPaymentId().equals(command.paymentId())) {
            throw new NotFoundException("DEBT_PAYMENT_RECONCILIATION_NOT_FOUND", "The debt payment has no reconciled expense.");
        }
        ExpenseResponse before = locked.expense();
        if (command.expectedExpenseId() == null || command.expectedReconciledAt() == null
                || !command.expectedExpenseId().equals(before.id())
                || before.reconciledAt() == null
                || !before.reconciledAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS)
                        .equals(command.expectedReconciledAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS))) {
            throw new ConflictException("RECONCILIATION_LINK_STALE",
                    "The current reconciliation is not the one that was reviewed. Review it again before unlinking.");
        }
        expensePort.unreconcile(command.accountId(), before.id());

        Optional<ExpenseResponse> generated = expensePort.findGeneratedByPayment(command.accountId(), command.paymentId());
        ReconciliationDifferenceTreatment previousTreatment = ReconciliationDifferenceTreatment.valueOf(before.reconciliationDifferenceTreatment());
        ReconciliationAmounts amounts = ReconciliationAmounts.of(before.amount(), payment.amount().amount(), previousTreatment);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("debtId", debt.id());
        metadata.put("paymentId", payment.id());
        metadata.put("expenseId", before.id());
        metadata.put("reason", reason);
        metadata.put("generatedExpenseId", generated.map(ExpenseResponse::id).orElse(null));
        putAmounts(metadata, amounts);
        Map<String, Object> previousState = new LinkedHashMap<>();
        previousState.put("reconciledDebtPaymentId", payment.id());
        previousState.put("differenceTreatment", previousTreatment.name());
        previousState.put("reconciledAt", before.reconciledAt() == null ? null : before.reconciledAt().toString());
        Map<String, Object> newState = new LinkedHashMap<>();
        newState.put("reconciledDebtPaymentId", null);
        newState.put("differenceTreatment", null);
        auditEventPort.record(new AuditEvent(
                EVENT_REVERTED, "DEBT_PAYMENT", payment.id(), command.accountId(),
                user.userId(), user.participantId(), metadata, previousState, newState
        ));
    }

    // ------------------------------------------------------------------ core

    private ExpenseResponse link(
            CurrentUser user,
            AccountAccess access,
            Debt debt,
            PaymentView payment,
            ExpenseReconciliationCandidate candidate,
            ReconcileExpenseRequestData data,
            String reason,
            String origin
    ) {
        Long accountId = debt.accountId();
        Optional<ExpenseResponse> generated = payment.id() == null
                ? Optional.empty()
                : expensePort.findGeneratedByPayment(accountId, payment.id());
        Evaluation evaluation = evaluate(debt, payment, Optional.empty(), candidate, generated, data.differenceTreatment(), false);
        if (!evaluation.blockingReasons().isEmpty()) {
            throw blocking(evaluation.blockingReasons().get(0));
        }
        if (evaluation.treatment() == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_TREATMENT_REQUIRED", "The monetary difference treatment is required.");
        }
        if (data.previewFingerprint() == null || !data.previewFingerprint().equals(evaluation.fingerprint())) {
            throw new ConflictException(
                    "RECONCILIATION_PREVIEW_STALE",
                    "The data changed since the preview was calculated. Review the preview again before confirming."
            );
        }
        Set<String> acknowledged = data.acknowledgedDifferences() == null ? Set.of() : new LinkedHashSet<>(data.acknowledgedDifferences());
        Set<String> required = new LinkedHashSet<>(evaluation.requiredAcknowledgements());
        if (!acknowledged.equals(required)) {
            throw new BusinessRuleViolationException(
                    "RECONCILIATION_DIFFERENCES_NOT_ACKNOWLEDGED",
                    "Every difference between the records must be explicitly acknowledged: " + required + "."
            );
        }
        ExpenseResponse reconciled = expensePort.reconcile(accountId, candidate.expense().id(), payment.id(), evaluation.treatment().name(), user.userId());

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("debtId", debt.id());
        metadata.put("paymentId", payment.id());
        metadata.put("expenseId", reconciled.id());
        metadata.put("reason", reason);
        metadata.put("origin", origin);
        metadata.put("acknowledgedDifferences", new ArrayList<>(required));
        metadata.put("differenceTreatment", evaluation.treatment().name());
        metadata.put("expenseDate", candidate.expense().expenseDate().toString());
        metadata.put("paymentDate", payment.date().toString());
        metadata.put("generatedExpenseId", generated.map(ExpenseResponse::id).orElse(null));
        metadata.put("previewFingerprint", evaluation.fingerprint());
        putAmounts(metadata, evaluation.amounts());
        Map<String, Object> previousState = new LinkedHashMap<>();
        previousState.put("reconciledDebtPaymentId", null);
        previousState.put("differenceTreatment", null);
        Map<String, Object> newState = new LinkedHashMap<>();
        newState.put("reconciledDebtPaymentId", payment.id());
        newState.put("differenceTreatment", evaluation.treatment().name());
        auditEventPort.record(new AuditEvent(
                EVENT_RECONCILED, "DEBT_PAYMENT", payment.id(), accountId,
                user.userId(), user.participantId(), metadata, previousState, newState
        ));
        return reconciled;
    }

    private DebtPaymentReconciliationResponse idempotentOrConflict(
            ReconcileDebtPaymentExpenseCommand command,
            DebtPayment payment,
            ExpenseResponse existing,
            ReconcileExpenseRequestData data
    ) {
        if (!existing.id().equals(data.expenseId())) {
            throw new ConflictException("DEBT_PAYMENT_ALREADY_RECONCILED", "The debt payment is already reconciled with another expense.");
        }
        ReconciliationDifferenceTreatment stored = ReconciliationDifferenceTreatment.valueOf(existing.reconciliationDifferenceTreatment());
        boolean treatmentRequired = ReconciliationAmounts.treatmentRequired(existing.amount(), payment.amount().amount());
        if (treatmentRequired && data.differenceTreatment() == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_TREATMENT_REQUIRED", "The monetary difference treatment is required.");
        }
        ReconciliationDifferenceTreatment requested = treatmentRequired ? data.differenceTreatment() : ReconciliationDifferenceTreatment.PAYMENT_ONLY;
        if (requested != stored) {
            throw new ConflictException(
                    "DEBT_PAYMENT_RECONCILIATION_TREATMENT_CONFLICT",
                    "The reconciliation already exists with a different treatment. Unlink it first to change the treatment."
            );
        }
        // Same expense and same treatment: a repeated request is a no-op (no write, no duplicated audit event).
        return toReconciliationResponse(command.accountId(), command.debtId(), payment, existing, expensePort.findGeneratedByPayment(command.accountId(), command.paymentId()));
    }

    private Evaluation evaluate(
            Debt debt,
            PaymentView payment,
            Optional<ExpenseResponse> existingForPayment,
            ExpenseReconciliationCandidate candidate,
            Optional<ExpenseResponse> generated,
            ReconciliationDifferenceTreatment requestedTreatment,
            boolean strictTreatment
    ) {
        ExpenseResponse expense = candidate.expense();
        List<String> reasons = new ArrayList<>(paymentLevelReasons(debt, payment, existingForPayment, expense.id()));
        if (candidate.blockingReason() != null) {
            reasons.add(candidate.blockingReason());
        }
        if (!payment.currency().equals(expense.currency())) {
            reasons.add("EXPENSE_RECONCILIATION_CURRENCY_MISMATCH");
        }
        List<String> distinctReasons = reasons.stream().distinct().toList();

        BigDecimal expenseAmount = expense.amount().setScale(2);
        BigDecimal paymentAmount = payment.amount().setScale(2);
        boolean required = ReconciliationAmounts.treatmentRequired(expenseAmount, paymentAmount);
        List<String> allowed = !required || expenseAmount.compareTo(paymentAmount) < 0
                ? List.of(ReconciliationDifferenceTreatment.PAYMENT_ONLY.name())
                : List.of(ReconciliationDifferenceTreatment.PAYMENT_ONLY.name(), ReconciliationDifferenceTreatment.PAYMENT_PLUS_EXCESS.name());

        ReconciliationDifferenceTreatment effective;
        if (!required) {
            if (requestedTreatment != null && requestedTreatment != ReconciliationDifferenceTreatment.PAYMENT_ONLY) {
                throw new BusinessRuleViolationException("RECONCILIATION_TREATMENT_INVALID", "No difference treatment applies when both amounts are equal.");
            }
            effective = ReconciliationDifferenceTreatment.PAYMENT_ONLY;
        } else if (requestedTreatment == null) {
            if (strictTreatment) {
                throw new BusinessRuleViolationException("RECONCILIATION_TREATMENT_REQUIRED", "The monetary difference treatment is required.");
            }
            effective = null;
        } else if (!ReconciliationAmounts.isAllowed(expenseAmount, paymentAmount, requestedTreatment)) {
            throw new BusinessRuleViolationException(
                    "RECONCILIATION_TREATMENT_INVALID",
                    "PAYMENT_PLUS_EXCESS is only valid when the expense is greater than the payment."
            );
        } else {
            effective = requestedTreatment;
        }

        // Provisional amounts (PAYMENT_ONLY) are shown while the user has not selected a treatment; they are never persisted.
        ReconciliationAmounts amounts = ReconciliationAmounts.of(expenseAmount, paymentAmount, effective);
        long days = ChronoUnit.DAYS.between(payment.date(), expense.expenseDate());
        boolean monthDifferent = !YearMonth.from(payment.date()).equals(YearMonth.from(expense.expenseDate()));
        boolean participantDifferent = !java.util.Objects.equals(payment.participantId(), expense.participantId());
        boolean paymentMethodDifferent = generated.isPresent() && !java.util.Objects.equals(generated.get().paymentMethodId(), expense.paymentMethodId());
        ReconciliationDifferencesResponse differences = new ReconciliationDifferencesResponse(
                amounts.amountDifference(), days, monthDifferent, participantDifferent, paymentMethodDifferent);
        List<String> acknowledgements = new ArrayList<>();
        if (amounts.amountDifference().signum() != 0) {
            acknowledgements.add("AMOUNT");
        }
        if (days != 0) {
            acknowledgements.add("DATE");
        }
        if (monthDifferent) {
            acknowledgements.add("MONTH_DIFFERENT");
        }
        if (participantDifferent) {
            acknowledgements.add("PARTICIPANT");
        }
        if (paymentMethodDifferent) {
            acknowledgements.add("PAYMENT_METHOD");
        }
        String fingerprint = fingerprint(debt, payment, generated, expense, effective);
        return new Evaluation(payment, expense, generated, distinctReasons, differences, acknowledgements, allowed, required, effective, amounts, fingerprint);
    }

    private List<String> paymentLevelReasons(Debt debt, PaymentView payment, Optional<ExpenseResponse> existingForPayment, Long candidateExpenseId) {
        List<String> reasons = new ArrayList<>(debtLevelReasons(debt));
        if (payment.status() != DebtPaymentStatus.ACTIVE) {
            reasons.add("DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_ACTIVE");
        }
        if (payment.cashflowTreatment() != DebtPaymentCashflowTreatment.CASH_OUTFLOW) {
            reasons.add("DEBT_PAYMENT_RECONCILIATION_PAYMENT_NOT_CASH_OUTFLOW");
        }
        if (existingForPayment.isPresent() && (candidateExpenseId == null || !existingForPayment.get().id().equals(candidateExpenseId))) {
            reasons.add("DEBT_PAYMENT_ALREADY_RECONCILED");
        }
        return reasons;
    }

    private List<String> debtLevelReasons(Debt debt) {
        List<String> reasons = new ArrayList<>();
        if (debt.state() == DebtState.CANCELLED) {
            reasons.add("DEBT_RECONCILIATION_DEBT_CANCELLED");
        }
        if (debt.sourceType() != DebtSourceType.MANUAL || debt.originExpenseId() != null) {
            reasons.add("DEBT_RECONCILIATION_DEBT_NOT_MANUAL");
        }
        if (budgetDebtImpactPort.hasImpactsForDebt(debt.accountId(), debt.id())) {
            reasons.add("DEBT_RECONCILIATION_BUDGET_IMPACT_NOT_SUPPORTED");
        }
        return reasons;
    }

    private static RuntimeException blocking(String code) {
        if ("DEBT_PAYMENT_ALREADY_RECONCILED".equals(code) || "EXPENSE_ALREADY_RECONCILED".equals(code)) {
            return new ConflictException(code, "The record is already reconciled.");
        }
        return new BusinessRuleViolationException(code, "The expense cannot be reconciled with this debt payment.");
    }

    // ------------------------------------------------------------------ mapping

    private ReconciliationCandidatesResponse.Candidate toCandidate(ExpenseReconciliationCandidate candidate, PaymentView payment, Optional<ExpenseResponse> generated) {
        ExpenseResponse expense = candidate.expense();
        BigDecimal difference = expense.amount().setScale(2).subtract(payment.amount().setScale(2));
        long days = ChronoUnit.DAYS.between(payment.date(), expense.expenseDate());
        List<String> reasons = new ArrayList<>();
        if (candidate.blockingReason() != null) {
            reasons.add(candidate.blockingReason());
        }
        return new ReconciliationCandidatesResponse.Candidate(
                expense,
                reasons.isEmpty(),
                reasons,
                difference,
                days,
                !YearMonth.from(payment.date()).equals(YearMonth.from(expense.expenseDate())),
                java.util.Objects.equals(payment.participantId(), expense.participantId()),
                generated.isEmpty() ? null : java.util.Objects.equals(generated.get().paymentMethodId(), expense.paymentMethodId())
        );
    }

    private ReconciliationPreviewResponse toPreview(Long accountId, Long debtId, Long paymentId, Evaluation evaluation) {
        PaymentView payment = evaluation.payment();
        ExpenseResponse expense = evaluation.expense();
        ReconciliationAmounts amounts = evaluation.amounts();
        YearMonth paymentPeriod = YearMonth.from(payment.date());
        YearMonth expensePeriod = YearMonth.from(expense.expenseDate());

        Map<YearMonth, BigDecimal[]> periods = new TreeMap<>();
        // index: 0 cashBefore, 1 cashAfter, 2 conceptualBefore, 3 conceptualAfter
        BigDecimal[] paymentBucket = periods.computeIfAbsent(paymentPeriod, key -> zeros());
        BigDecimal[] expenseBucket = periods.computeIfAbsent(expensePeriod, key -> zeros());
        paymentBucket[0] = paymentBucket[0].add(amounts.paymentAmount());
        expenseBucket[0] = expenseBucket[0].add(amounts.expenseAmount());
        paymentBucket[1] = paymentBucket[1].add(amounts.paymentAmount());
        expenseBucket[1] = expenseBucket[1].add(amounts.excessCashAmount());
        expenseBucket[2] = expenseBucket[2].add(amounts.expenseAmount());
        expenseBucket[3] = expenseBucket[3].add(amounts.expenseAmount());
        evaluation.generated().ifPresent(generatedExpense -> {
            BigDecimal[] bucket = periods.computeIfAbsent(YearMonth.from(generatedExpense.expenseDate()), key -> zeros());
            bucket[2] = bucket[2].add(generatedExpense.amount().setScale(2));
        });

        BigDecimal[] total = zeros();
        List<ReconciliationPreviewResponse.PeriodImpact> periodImpacts = new ArrayList<>();
        periods.forEach((period, values) -> {
            periodImpacts.add(new ReconciliationPreviewResponse.PeriodImpact(period.toString(), values[0], values[1], values[2], values[3]));
            for (int i = 0; i < total.length; i++) {
                total[i] = total[i].add(values[i]);
            }
        });
        ReconciliationPreviewResponse.Impact impact = new ReconciliationPreviewResponse.Impact(
                periodImpacts,
                new ReconciliationPreviewResponse.RangeImpact(total[0], total[1], total[2], total[3]),
                payment.date(),
                amounts.excessCashAmount().signum() > 0 ? expense.expenseDate() : null,
                expensePeriod.toString(),
                paymentPeriod.toString(),
                new ReconciliationPreviewResponse.BudgetImpact(
                        false,
                        amounts.expenseAmount(),
                        expense.categoryId(),
                        expense.participantId(),
                        expensePeriod.toString(),
                        "Manual budget execution of the original expense is preserved; the expense generated from a debt payment never executes the manual budget."
                )
        );
        return new ReconciliationPreviewResponse(
                accountId,
                debtId,
                paymentId,
                expense.id(),
                new ReconciliationPreviewResponse.PaymentSummary(
                        payment.amount(), payment.capital(), payment.interest(), payment.date(), payment.participantId(),
                        payment.status().name(), payment.cashflowTreatment().name(), evaluation.generated().isPresent()),
                expense,
                evaluation.blockingReasons().isEmpty(),
                evaluation.blockingReasons(),
                evaluation.differences(),
                evaluation.requiredAcknowledgements(),
                evaluation.allowedTreatments(),
                evaluation.treatmentRequired(),
                evaluation.treatment() == null ? null : evaluation.treatment().name(),
                ReconciliationAmountsResponse.from(amounts),
                impact,
                evaluation.fingerprint()
        );
    }

    private DebtPaymentReconciliationResponse toReconciliationResponse(
            Long accountId,
            Long debtId,
            DebtPayment payment,
            ExpenseResponse expense,
            Optional<ExpenseResponse> generated
    ) {
        ReconciliationDifferenceTreatment treatment = ReconciliationDifferenceTreatment.valueOf(expense.reconciliationDifferenceTreatment());
        ReconciliationAmounts amounts = ReconciliationAmounts.of(expense.amount(), payment.amount().amount(), treatment);
        ReconciliationDifferencesResponse differences = new ReconciliationDifferencesResponse(
                amounts.amountDifference(),
                ChronoUnit.DAYS.between(payment.paymentDate(), expense.expenseDate()),
                !YearMonth.from(payment.paymentDate()).equals(YearMonth.from(expense.expenseDate())),
                !java.util.Objects.equals(payment.participantId(), expense.participantId()),
                generated.isPresent() && !java.util.Objects.equals(generated.get().paymentMethodId(), expense.paymentMethodId())
        );
        return new DebtPaymentReconciliationResponse(
                accountId, debtId, payment.id(), expense.id(), expense,
                amounts.paymentAmount(), payment.paymentDate(), treatment.name(),
                expense.reconciledAt(), expense.reconciledBy(), differences, ReconciliationAmountsResponse.from(amounts)
        );
    }

    private static void putAmounts(Map<String, Object> metadata, ReconciliationAmounts amounts) {
        metadata.put("expenseAmount", amounts.expenseAmount().toPlainString());
        metadata.put("paymentAmount", amounts.paymentAmount().toPlainString());
        metadata.put("amountDifference", amounts.amountDifference().toPlainString());
        metadata.put("coveredAmount", amounts.coveredAmount().toPlainString());
        metadata.put("cashOutflowAmount", amounts.cashOutflowAmount().toPlainString());
        metadata.put("excessCashAmount", amounts.excessCashAmount().toPlainString());
        metadata.put("recordDifferenceAmount", amounts.recordDifferenceAmount().toPlainString());
        metadata.put("paymentAboveExpenseAmount", amounts.paymentAboveExpenseAmount().toPlainString());
        metadata.put("cashDuplicateRemovedAmount", amounts.cashDuplicateRemovedAmount().toPlainString());
    }

    private static BigDecimal[] zeros() {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        return new BigDecimal[]{zero, zero, zero, zero};
    }

    // ------------------------------------------------------------------ fingerprint

    /**
     * Deterministic SHA-256 over every datum the preview depends on. The payment id is deliberately excluded so a
     * preview computed for a payment that is not registered yet matches the one recomputed after it is saved.
     */
    static String fingerprint(Debt debt, PaymentView payment, Optional<ExpenseResponse> generated, ExpenseResponse expense, ReconciliationDifferenceTreatment treatment) {
        StringBuilder canonical = new StringBuilder(FINGERPRINT_VERSION)
                .append("|account=").append(debt.accountId())
                .append("|debt=").append(debt.id())
                .append("|debtState=").append(debt.state())
                .append("|debtSource=").append(debt.sourceType())
                .append("|debtOrigin=").append(debt.originExpenseId())
                .append("|treatment=").append(treatment == null ? "-" : treatment.name())
                .append("|pAmount=").append(plain(payment.amount()))
                .append("|pCapital=").append(plain(payment.capital()))
                .append("|pInterest=").append(plain(payment.interest()))
                .append("|pDate=").append(payment.date())
                .append("|pParticipant=").append(payment.participantId())
                .append("|pType=").append(payment.type())
                .append("|pStatus=").append(payment.status())
                .append("|pCashflow=").append(payment.cashflowTreatment())
                .append("|gen=").append(generated.map(g -> g.id() + ":" + plain(g.amount()) + ":" + g.expenseDate() + ":" + g.status() + ":" + g.paymentMethodId()).orElse("-"))
                .append("|eId=").append(expense.id())
                .append("|eAmount=").append(plain(expense.amount()))
                .append("|eDate=").append(expense.expenseDate())
                .append("|eParticipant=").append(expense.participantId())
                .append("|ePaymentMethod=").append(expense.paymentMethodId())
                .append("|eCategory=").append(expense.categoryId())
                .append("|eState=").append(expense.paymentState())
                .append("|eStatus=").append(expense.status())
                .append("|eType=").append(expense.expenseType())
                .append("|eSource=").append(expense.sourceType())
                .append("|eCurrency=").append(expense.currency())
                .append("|eReconciled=").append(expense.reconciledDebtPaymentId());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available.", ex);
        }
    }

    private static String plain(BigDecimal value) {
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }

    // ------------------------------------------------------------------ helpers

    private PaymentView proposedPayment(ReconciliationPreviewCommand command, AccountAccess access) {
        ReconciliationPreviewCommand.ProposedPayment proposed = command.proposedPayment();
        if (proposed == null || proposed.paymentDate() == null || proposed.capitalAmount() == null || proposed.interestAmount() == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_PROPOSED_PAYMENT_REQUIRED", "A payment id or a proposed payment is required.");
        }
        Long participantId = assignedParticipantValidator.resolveAssignedParticipantId(access, proposed.participantId());
        BigDecimal capital = proposed.capitalAmount().amount().setScale(2, java.math.RoundingMode.UNNECESSARY);
        BigDecimal interest = proposed.interestAmount().amount().setScale(2, java.math.RoundingMode.UNNECESSARY);
        BigDecimal total = capital.add(interest);
        if (total.signum() <= 0) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_AMOUNT_INVALID", "Debt payment amount must be greater than zero.");
        }
        return new PaymentView(
                null, total, capital, interest, proposed.paymentDate(), participantId,
                proposed.paymentType() == null ? DebtPaymentType.INSTALLMENT : proposed.paymentType(),
                DebtPaymentStatus.ACTIVE, DebtPaymentCashflowTreatment.CASH_OUTFLOW, "COP"
        );
    }

    private static ReconcileExpenseRequestData requireData(ReconcileExpenseRequestData data) {
        if (data == null || data.expenseId() == null) {
            throw new BusinessRuleViolationException("RECONCILIATION_EXPENSE_REQUIRED", "The expense to reconcile is required.");
        }
        return data;
    }

    private static String normalizeReason(String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.length() < MIN_REASON_LENGTH || trimmed.length() > MAX_REASON_LENGTH) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_RECONCILIATION_REASON_INVALID",
                    "Reason must have between " + MIN_REASON_LENGTH + " and " + MAX_REASON_LENGTH + " characters."
            );
        }
        return trimmed;
    }

    private void ensureCanMutateExpense(ExpenseResponse expense, AccountAccess access, Long participantId) {
        if (expense.participantId().equals(participantId) || access.membership().role() == AccountParticipantRole.ACCOUNT_ADMIN) {
            return;
        }
        throw new ForbiddenOperationException("DEBT_PAYMENT_RECONCILIATION_NOT_ALLOWED", "Reconciling this expense is not allowed.");
    }

    private Debt findDebt(Long accountId, Long debtId) {
        return debtRepository.findByAccountIdAndId(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
    }

    private Debt lockDebt(Long accountId, Long debtId) {
        return debtRepository.findByAccountIdAndIdForUpdate(accountId, debtId)
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
    }

    private DebtPayment findPayment(Long accountId, Long debtId, Long paymentId) {
        return paymentRepository.findByAccountIdAndDebtIdAndId(accountId, debtId, paymentId)
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_NOT_FOUND", "Debt payment was not found."));
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    // ------------------------------------------------------------------ value types

    record PaymentView(
            Long id,
            BigDecimal amount,
            BigDecimal capital,
            BigDecimal interest,
            LocalDate date,
            Long participantId,
            DebtPaymentType type,
            DebtPaymentStatus status,
            DebtPaymentCashflowTreatment cashflowTreatment,
            String currency
    ) {
        static PaymentView of(DebtPayment payment) {
            return new PaymentView(
                    payment.id(),
                    payment.amount().amount(),
                    payment.capitalAmount().amount(),
                    payment.interestAmount().amount(),
                    payment.paymentDate(),
                    payment.participantId(),
                    payment.paymentType(),
                    payment.status(),
                    payment.cashflowTreatment(),
                    payment.amount().currency().name()
            );
        }
    }

    record Evaluation(
            PaymentView payment,
            ExpenseResponse expense,
            Optional<ExpenseResponse> generated,
            List<String> blockingReasons,
            ReconciliationDifferencesResponse differences,
            List<String> requiredAcknowledgements,
            List<String> allowedTreatments,
            boolean treatmentRequired,
            ReconciliationDifferenceTreatment treatment,
            ReconciliationAmounts amounts,
            String fingerprint
    ) {
    }
}
