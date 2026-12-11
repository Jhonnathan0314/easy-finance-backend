package com.easyfinance.budgets.application.port.in;

import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationApplyView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationPlanView;

public interface BudgetPeriodAdaptationPort {

    /** Read-only plan with the operative resolver of the account. */
    AdaptationPlanView preview(Long accountId);

    /** Applies the plan identified by {@code planHash} (all or nothing); idempotent per (account, planHash). */
    AdaptationApplyView apply(Long accountId, String planHash);
}
