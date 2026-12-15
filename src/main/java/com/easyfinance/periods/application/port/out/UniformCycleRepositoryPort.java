package com.easyfinance.periods.application.port.out;

import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactRow;
import com.easyfinance.periods.domain.PeriodType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * CICLOS-01 F2 persistence of {@code applyUniform}. Plain JDBC on purpose: the order of the statements matters because the budget overlap trigger and the
 * impact/derived-sub-budget unique indexes are not deferrable. Every write method requires the transaction and the lock taken by {@link #lockForUniform}.
 */
public interface UniformCycleRepositoryPort {

    /** Lock order of COR-04B: (1) account row FOR NO KEY UPDATE (exclusive against every FOR SHARE impact/payment writer), (2) budget rows by id, (3) the V34 advisory lock. */
    void lockForUniform(Long accountId);

    List<BudgetRow> budgets(Long accountId);

    /** Every debt-installment impact (any status) with the immutable calendar of its debt. */
    List<ImpactRow> impacts(Long accountId);

    /** Budget id of the derived sub-budget of each impact: impactId -> sub_budgets.budget_id (for the coherence postcondition). */
    Map<Long, Long> derivedSubBudgetBudget(Long accountId);

    void updateBudgetWindow(Long accountId, Long budgetId, PeriodType type, LocalDate start, LocalDate end, Long updatedBy);

    Long createBudget(Long accountId, ResolvedPeriod period, Long createdBy);

    Map<YearMonth, Long> budgetIdsByLabel(Long accountId);

    /** Moves an impact and its 1:1 derived sub-budget to the budget of the new label. */
    void moveImpact(Long accountId, Long impactId, Long subBudgetId, Long targetBudgetId, YearMonth label);

    /** Replaces every validity by ONE retroactive validity (cycle_start_day, 2000-01). Returns the id of the stored validity. */
    Long replaceValidities(Long accountId, int day, Long createdBy);

    /** Hashes of the data the operation must never change (expenses, incomes, manual plans, impact amounts, debt payments, explicit income assignments). */
    Map<String, String> originFingerprint(Long accountId);

    long explicitIncomeAssignments(Long accountId);

    BigDecimal activeExpensesTotal(Long accountId, LocalDate from, LocalDate to);

    void setLockTimeout(String timeout);
}
