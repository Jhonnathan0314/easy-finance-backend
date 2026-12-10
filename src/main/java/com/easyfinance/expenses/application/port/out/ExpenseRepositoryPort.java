package com.easyfinance.expenses.application.port.out;

import com.easyfinance.expenses.application.query.CreditCardClosingQuery;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.application.response.PageResponse;
import com.easyfinance.expenses.domain.model.Expense;

import java.util.List;
import java.util.Optional;

public interface ExpenseRepositoryPort {

    Expense save(Expense expense);

    List<Expense> saveAll(List<Expense> expenses);

    Optional<Expense> findByAccountIdAndId(Long accountId, Long expenseId);

    PageResponse<Expense> findAll(ListExpensesQuery query);

    boolean existsActiveBySourceDebtPaymentId(Long accountId, Long debtPaymentId);

    Optional<Expense> findActiveBySourceDebtPaymentId(Long accountId, Long debtPaymentId);

    List<Expense> findEligibleForClosing(CreditCardClosingQuery query);

    /**
     * Locks the candidate rows (ordered by id) and then re-evaluates the eligibility with the committed state, so a
     * concurrent reconciliation or state change is observed before anything is written.
     */
    List<Expense> findEligibleForClosingForUpdate(CreditCardClosingQuery query, List<Long> candidateIds);

    Optional<Expense> findByAccountIdAndIdForUpdate(Long accountId, Long expenseId);

    Optional<Expense> findByReconciledDebtPaymentId(Long accountId, Long debtPaymentId);

    boolean existsReconciledByDebtId(Long accountId, Long debtId);

    /** Active expenses (not generated from a debt payment) in the date range, used to look for reconciliation candidates. */
    List<Expense> findReconciliationCandidates(Long accountId, java.time.LocalDate from, java.time.LocalDate to, int limit);

    /** Persists ONLY the reconciliation columns of the expense. */
    Expense saveReconciliation(Expense expense);
}
