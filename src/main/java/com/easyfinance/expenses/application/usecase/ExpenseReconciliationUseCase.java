package com.easyfinance.expenses.application.usecase;

import com.easyfinance.expenses.application.port.in.ExpenseReconciliationPort;
import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.application.response.ExpenseReconciliationCandidate;
import com.easyfinance.expenses.application.response.ExpenseResponse;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpenseReconciliation;
import com.easyfinance.expenses.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Service
public class ExpenseReconciliationUseCase implements ExpenseReconciliationPort {

    static final int MAX_CANDIDATES = 200;

    private final ExpenseRepositoryPort expenseRepository;
    private com.easyfinance.shared.application.CashReferenceGuardPort referenceGuard;
    private com.easyfinance.shared.application.FundReferenceGuardPort fundGuard;
    private com.easyfinance.shared.application.CardReferenceGuardPort cardGuard;
    private com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard;
    private com.easyfinance.shared.application.ProjectReferenceGuardPort projectGuard;

    /** EF-12: reconciling changes the effective amount of the expense, which an active asset capitalization references. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAssetGuard(com.easyfinance.shared.application.AssetReferenceGuardPort assetGuard) {
        this.assetGuard = assetGuard;
    }

    /** EF-11: reconciling lowers the effective amount, which cannot fall below what card refunds / classifications reference. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCardGuard(com.easyfinance.shared.application.CardReferenceGuardPort cardGuard) {
        this.cardGuard = cardGuard;
    }

    /** EF-10: reconciling lowers the effective amount of the expense, which cannot fall below what fund utilizations cover. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFundGuard(com.easyfinance.shared.application.FundReferenceGuardPort fundGuard) {
        this.fundGuard = fundGuard;
    }

    /** EF-09: reconciling changes the effective amount of the expense (EF-03), so an expense that money-lent movements reference cannot be reconciled. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReferenceGuard(com.easyfinance.shared.application.CashReferenceGuardPort referenceGuard) {
        this.referenceGuard = referenceGuard;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProjectGuard(com.easyfinance.shared.application.ProjectReferenceGuardPort projectGuard) {
        this.projectGuard = projectGuard;
    }

    public ExpenseReconciliationUseCase(ExpenseRepositoryPort expenseRepository) {
        this.expenseRepository = expenseRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExpenseReconciliationCandidate> findCandidates(Long accountId, LocalDate from, LocalDate to) {
        return expenseRepository.findReconciliationCandidates(accountId, from, to, MAX_CANDIDATES).stream()
                .map(expense -> new ExpenseReconciliationCandidate(toResponse(expense), expense.reconciliationBlockingReason()))
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ExpenseReconciliationCandidate lockForReconciliation(Long accountId, Long expenseId) {
        Expense expense = expenseRepository.findByAccountIdAndIdForUpdate(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        return new ExpenseReconciliationCandidate(toResponse(expense), expense.reconciliationBlockingReason());
    }

    @Override
    @Transactional(readOnly = true)
    public ExpenseReconciliationCandidate inspect(Long accountId, Long expenseId) {
        Expense expense = expenseRepository.findByAccountIdAndId(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        return new ExpenseReconciliationCandidate(toResponse(expense), expense.reconciliationBlockingReason());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ExpenseResponse> findGeneratedByPayment(Long accountId, Long debtPaymentId) {
        return expenseRepository.findActiveBySourceDebtPaymentId(accountId, debtPaymentId).map(ExpenseReconciliationUseCase::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ExpenseResponse> findByPayment(Long accountId, Long debtPaymentId) {
        return expenseRepository.findByReconciledDebtPaymentId(accountId, debtPaymentId).map(ExpenseReconciliationUseCase::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsForDebt(Long accountId, Long debtId) {
        return expenseRepository.existsReconciledByDebtId(accountId, debtId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ExpenseResponse reconcile(Long accountId, Long expenseId, Long debtPaymentId, String differenceTreatment, Long reconciledByUserId) {
        Expense expense = expenseRepository.findByAccountIdAndIdForUpdate(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        ReconciliationDifferenceTreatment treatment;
        try {
            treatment = ReconciliationDifferenceTreatment.valueOf(differenceTreatment);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BusinessRuleViolationException("RECONCILIATION_TREATMENT_INVALID", "Difference treatment is invalid.");
        }
        if (debtPaymentId == null || reconciledByUserId == null) {
            throw new BusinessRuleViolationException("EXPENSE_RECONCILIATION_REQUIRED", "Reconciliation data is required.");
        }
        if (referenceGuard != null && referenceGuard.isReferenced(accountId, com.easyfinance.shared.application.CashReferenceGuardPort.RecordKind.EXPENSE, expenseId)) {
            throw new com.easyfinance.shared.domain.ConflictException(com.easyfinance.shared.application.CashReferenceGuardPort.REFERENCED_CODE,
                    "The expense is referenced by active money-lent movements; it cannot be reconciled with a debt payment. Cancel or replace those movements first.");
        }
        if (fundGuard != null) {
            fundGuard.requireExpenseReconciliation(accountId, expenseId, debtPaymentId, treatment.name());
        }
        if (cardGuard != null) {
            cardGuard.requireExpenseReconciliation(accountId, expenseId, debtPaymentId, treatment.name());
        }
        if (assetGuard != null) {
            assetGuard.requireExpenseNotReferenced(accountId, expenseId);
        }
        if (projectGuard != null) {
            projectGuard.requireExpenseNotReconciled(accountId, expenseId);
        }
        Expense reconciled = expense.reconcile(new ExpenseReconciliation(debtPaymentId, treatment, Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS), reconciledByUserId));
        return toResponse(expenseRepository.saveReconciliation(reconciled));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ExpenseResponse unreconcile(Long accountId, Long expenseId) {
        Expense expense = expenseRepository.findByAccountIdAndIdForUpdate(accountId, expenseId)
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        return toResponse(expenseRepository.saveReconciliation(expense.unreconcile()));
    }

    static ExpenseResponse toResponse(Expense expense) {
        return new ExpenseResponse(
                expense.id(),
                expense.accountId(),
                expense.categoryId(),
                expense.paymentMethodId(),
                expense.participantId(),
                expense.description(),
                expense.amount().amount(),
                expense.amount().currency().name(),
                expense.expenseDate(),
                expense.paymentState().name(),
                expense.status().name(),
                expense.expenseType().name(),
                expense.sourceType().name(),
                expense.sourceDebtPaymentId(),
                expense.sourceDebtId(),
                expense.createdAt(),
                expense.updatedAt(),
                expense.reconciliation() == null ? null : expense.reconciliation().debtPaymentId(),
                expense.reconciliation() == null ? null : expense.reconciliation().differenceTreatment().name(),
                expense.reconciliation() == null ? null : expense.reconciliation().reconciledAt(),
                expense.reconciliation() == null ? null : expense.reconciliation().reconciledBy()
        );
    }
}
