package com.easyfinance.income.application.port.in;

import com.easyfinance.income.application.command.AssignIncomePeriodCommand;
import com.easyfinance.income.application.command.AssignIncomePeriodsCommand;
import com.easyfinance.income.application.response.IncomePeriodAssignmentResponse;
import com.easyfinance.income.application.response.IncomeResponse;

public interface AssignIncomePeriodPort {
    IncomeResponse assignPeriod(AssignIncomePeriodCommand command);

    IncomePeriodAssignmentResponse assignPeriods(AssignIncomePeriodsCommand command);
}
