package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.command.UpdateDebtBudgetPlanCommand;
import com.easyfinance.debts.application.response.DebtResponse;

public interface UpdateDebtBudgetPlanPort {
    DebtResponse updateDebtBudgetPlan(UpdateDebtBudgetPlanCommand command);
}
