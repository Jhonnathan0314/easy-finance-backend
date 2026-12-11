package com.easyfinance.budgets.application.port.out;

import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.periods.domain.PeriodType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface BudgetPeriodAdaptationRepositoryPort {

    record AppliedAdaptation(Long id, Long accountId, String planHash, Instant appliedAt, int itemsCount, String summaryJson) {
    }

    record BudgetStats(int activeSubBudgets, BigDecimal plannedTotal, Map<String, Integer> impactsByStatus) {
    }

    record OutOfRangePayment(Long debtId, Long paymentId, LocalDate date) {
    }

    record CountSum(long count, BigDecimal sum) {
    }

    /**
     * Serialises every writer of the account's budgets and validities, in a deadlock-free order: account row (NO KEY UPDATE, like the period-config writer),
     * budget rows by id (the order a budget UPDATE takes them: row, then the overlap trigger's advisory lock) and finally the V34 advisory lock.
     */
    void lockAccount(Long accountId);

    /** Every budget of the account, fresh. */
    List<Budget> findBudgets(Long accountId);

    /** Updates ONLY period_type, period_start, period_end, updated_at and updated_by. */
    void updatePeriod(Long accountId, Long budgetId, PeriodType type, LocalDate start, LocalDate end, Long updatedBy);

    Optional<AppliedAdaptation> findApplied(Long accountId, String planHash);

    AppliedAdaptation insertApplied(Long accountId, String planHash, Long appliedBy, int itemsCount, String summaryJson);

    BudgetStats stats(Long accountId, Long budgetId);

    /**
     * Payments (and the expenses generated from them) of the debts that have a PAID impact in the budget, dated inside the CURRENT range of the
     * budget but outside the TARGET range.
     */
    List<OutOfRangePayment> paidImpactDatesOutsideTarget(Long accountId, Long budgetId, LocalDate currentStart, LocalDate currentEnd, LocalDate targetStart, LocalDate targetEnd);

    CountSum activeExpenses(Long accountId, LocalDate from, LocalDate to);
}
