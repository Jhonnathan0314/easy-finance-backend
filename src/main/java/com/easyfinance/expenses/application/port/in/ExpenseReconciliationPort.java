package com.easyfinance.expenses.application.port.in;

import com.easyfinance.expenses.application.response.ExpenseReconciliationCandidate;
import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Expense side of the EF-03 reconciliation. These operations do NOT authorize the caller: the debts module
 * (which owns the use case, the debt lock and the audit) authorizes before calling them, and every method that
 * writes must run inside the caller's transaction.
 */
public interface ExpenseReconciliationPort {

    List<ExpenseReconciliationCandidate> findCandidates(Long accountId, LocalDate from, LocalDate to);

    /** Takes the expense row lock (after the debt lock) and returns the current state with its blocking reason. */
    ExpenseReconciliationCandidate lockForReconciliation(Long accountId, Long expenseId);

    /** Same as {@link #lockForReconciliation} but without taking the lock (previews and read-only queries). */
    ExpenseReconciliationCandidate inspect(Long accountId, Long expenseId);

    /** The active expense generated from the payment (source_type DEBT_PAYMENT), if any. */
    Optional<ExpenseResponse> findGeneratedByPayment(Long accountId, Long debtPaymentId);

    Optional<ExpenseResponse> findByPayment(Long accountId, Long debtPaymentId);

    boolean existsForDebt(Long accountId, Long debtId);

    ExpenseResponse reconcile(Long accountId, Long expenseId, Long debtPaymentId, String differenceTreatment, Long reconciledByUserId);

    ExpenseResponse unreconcile(Long accountId, Long expenseId);
}
