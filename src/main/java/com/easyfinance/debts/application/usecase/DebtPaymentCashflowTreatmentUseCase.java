package com.easyfinance.debts.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand;
import com.easyfinance.debts.application.port.in.ReclassifyDebtPaymentCashflowTreatmentPort;
import com.easyfinance.debts.application.port.out.DebtPaymentRepositoryPort;
import com.easyfinance.debts.application.port.out.DebtRepositoryPort;
import com.easyfinance.debts.application.response.DebtPaymentResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtPayment;
import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentStatus;
import com.easyfinance.debts.domain.model.DebtState;
import com.easyfinance.expenses.application.port.in.DebtPaymentExpenseQueryPort;
import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Changes only the cash-flow treatment of an active debt payment (EF-02). It does not touch amounts, dates, the debt
 * balance/state, budget impacts or associated expenses. Concurrency is handled with the same debt row lock used by
 * register/update/cancel, and the functional audit event is written in the same transaction.
 */
@Service
public class DebtPaymentCashflowTreatmentUseCase implements ReclassifyDebtPaymentCashflowTreatmentPort {

    public static final String EVENT_TYPE = "DEBT_PAYMENT_CASHFLOW_TREATMENT_CHANGED";
    static final int MIN_REASON_LENGTH = 5;
    static final int MAX_REASON_LENGTH = 500;

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final DebtRepositoryPort debtRepository;
    private final DebtPaymentRepositoryPort paymentRepository;
    private final DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort;
    private final AuditEventPort auditEventPort;
    private final ExpenseReconciliationPort expenseReconciliationPort;
    /** EF-09: MEMBERs cannot change the cash effect of a payment that moves a financial account they do not own. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.shared.application.FinancialAccountOwnershipPort ownership;

    public DebtPaymentCashflowTreatmentUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            DebtRepositoryPort debtRepository,
            DebtPaymentRepositoryPort paymentRepository,
            DebtPaymentExpenseQueryPort debtPaymentExpenseQueryPort,
            AuditEventPort auditEventPort,
            ExpenseReconciliationPort expenseReconciliationPort
    ) {
        this.expenseReconciliationPort = expenseReconciliationPort;
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.debtRepository = debtRepository;
        this.paymentRepository = paymentRepository;
        this.debtPaymentExpenseQueryPort = debtPaymentExpenseQueryPort;
        this.auditEventPort = auditEventPort;
    }

    @Override
    @Transactional
    public DebtPaymentResponse reclassifyCashflowTreatment(ReclassifyDebtPaymentCashflowTreatmentCommand command) {
        CurrentUser currentUser = currentUser();
        com.easyfinance.accounts.application.service.AccountAccess access = accountAuthorizationService.requireActiveMemberForActiveAccount(command.accountId(), currentUser.participantId());
        if (command.cashflowTreatment() == null) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_CASHFLOW_TREATMENT_REQUIRED", "Cash-flow treatment is required.");
        }
        String reason = normalizeReason(command.reason());

        Debt debt = debtRepository.findByAccountIdAndIdForUpdate(command.accountId(), command.debtId())
                .orElseThrow(() -> new NotFoundException("DEBT_NOT_FOUND", "Debt was not found."));
        DebtPayment payment = paymentRepository.findByAccountIdAndDebtIdAndId(command.accountId(), command.debtId(), command.paymentId())
                .orElseThrow(() -> new NotFoundException("DEBT_PAYMENT_NOT_FOUND", "Debt payment was not found."));
        if (payment.status() != DebtPaymentStatus.ACTIVE) {
            throw new BusinessRuleViolationException("DEBT_PAYMENT_NOT_ACTIVE", "Debt payment is already cancelled.");
        }
        if (debt.state() == DebtState.CANCELLED) {
            throw new BusinessRuleViolationException("DEBT_CANCELLED", "Debt is cancelled.");
        }

        boolean hasActiveExpense = debtPaymentExpenseQueryPort.hasActiveExpenseForDebtPayment(command.accountId(), payment.id());
        DebtPaymentCashflowTreatment previous = payment.cashflowTreatment();
        DebtPaymentCashflowTreatment requested = command.cashflowTreatment();
        if (previous == requested) {
            return toResponse(payment, hasActiveExpense);
        }
        if (requested == DebtPaymentCashflowTreatment.ALREADY_WITHHELD
                && expenseReconciliationPort.findByPayment(command.accountId(), payment.id()).isPresent()) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_RECONCILED_CASHFLOW_TREATMENT_NOT_ALLOWED",
                    "A payment reconciled with an expense cannot be marked as already withheld. Unlink the reconciliation first."
            );
        }
        if (requested == DebtPaymentCashflowTreatment.ALREADY_WITHHELD && hasActiveExpense) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_ALREADY_WITHHELD_EXPENSE_NOT_ALLOWED",
                    "A payment with an active associated expense cannot be marked as already withheld."
            );
        }

        if (ownership != null && payment.paymentMethodId() != null
                && access.membership().role() != com.easyfinance.accounts.domain.model.AccountParticipantRole.ACCOUNT_ADMIN) {
            ownership.requireOwnedByMember(payment.accountId(), payment.paymentMethodId(), payment.paymentDate(), access.membership().participantId(), DebtCapitalMovementUseCase.FORBIDDEN_CODE);
        }
        DebtPayment saved = paymentRepository.save(payment.reclassifyCashflowTreatment(requested));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("debtId", debt.id());
        metadata.put("paymentId", saved.id());
        metadata.put("reason", reason);
        auditEventPort.record(new AuditEvent(
                EVENT_TYPE,
                "DEBT_PAYMENT",
                saved.id(),
                saved.accountId(),
                currentUser.userId(),
                currentUser.participantId(),
                metadata,
                Map.of("cashflowTreatment", previous.name()),
                Map.of("cashflowTreatment", requested.name())
        ));
        return toResponse(saved, hasActiveExpense);
    }

    private static String normalizeReason(String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.length() < MIN_REASON_LENGTH || trimmed.length() > MAX_REASON_LENGTH) {
            throw new BusinessRuleViolationException(
                    "DEBT_PAYMENT_CASHFLOW_REASON_INVALID",
                    "Reason must have between " + MIN_REASON_LENGTH + " and " + MAX_REASON_LENGTH + " characters."
            );
        }
        return trimmed;
    }

    private CurrentUser currentUser() {
        return currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    private DebtPaymentResponse toResponse(DebtPayment payment, boolean hasAssociatedExpense) {
        return new DebtPaymentResponse(
                payment.id(), payment.accountId(), payment.debtId(), payment.participantId(), payment.paymentType().name(),
                payment.amount().amount(), payment.capitalAmount().amount(), payment.interestAmount().amount(),
                payment.amount().currency().name(), payment.paymentDate(), payment.notes(), payment.status().name(),
                payment.createdAt(), payment.updatedAt(), hasAssociatedExpense, payment.cashflowTreatment().name(),
                expenseReconciliationPort.findByPayment(payment.accountId(), payment.id()).map(com.easyfinance.expenses.application.response.ExpenseResponse::id).orElse(null),
                null,
                payment.paymentMethodId()
        );
    }
}
