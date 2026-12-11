package com.easyfinance.budgets.application.port.out;

import com.easyfinance.budgets.application.query.ListBudgetsQuery;
import com.easyfinance.budgets.application.response.PageResponse;
import com.easyfinance.budgets.domain.model.Budget;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface BudgetRepositoryPort {
    Budget save(Budget budget);

    Optional<Budget> findByAccountIdAndId(Long accountId, Long budgetId);

    Optional<Budget> findByAccountIdAndYearAndMonth(Long accountId, Integer year, Integer month);

    /** The budget with the probe's label (returned as stored when it already exists), or the probe persisted with its snapshot. */
    Budget getOrCreate(Budget probe);

    /** The budget whose snapshot contains the date (at most one: snapshots of an account never overlap). */
    Optional<Budget> findContaining(Long accountId, LocalDate date);

    /** Budgets of the account whose snapshot intersects [start, end], excluding {@code excludeBudgetId} when not null. */
    List<Budget> findOverlapping(Long accountId, LocalDate start, LocalDate end, Long excludeBudgetId);

    /** Budgets with label (year, month) >= the given one, ascending. */
    List<Budget> findFromLabel(Long accountId, Integer year, Integer month);

    PageResponse<Budget> findAll(ListBudgetsQuery query);
}
