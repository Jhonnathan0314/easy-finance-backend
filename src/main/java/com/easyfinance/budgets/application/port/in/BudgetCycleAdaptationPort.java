package com.easyfinance.budgets.application.port.in;

import com.easyfinance.budgets.application.response.CycleAdaptationProposalResponse;

public interface BudgetCycleAdaptationPort {
    CycleAdaptationProposalResponse propose(Long accountId, Integer cycleStartDay, Integer effectiveYear, Integer effectiveMonth);
}
