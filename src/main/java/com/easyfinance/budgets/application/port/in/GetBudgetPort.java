package com.easyfinance.budgets.application.port.in;

import com.easyfinance.budgets.application.response.BudgetDetailResponse;
import com.easyfinance.periods.domain.PeriodType;

public interface GetBudgetPort {
    BudgetDetailResponse getBudget(Long accountId, Integer year, Integer month);

    /** With {@code periodType} not null the stored budget must have that type, otherwise 404 BUDGET_NOT_FOUND (disambiguation). */
    BudgetDetailResponse getBudget(Long accountId, Integer year, Integer month, PeriodType periodType);
}
