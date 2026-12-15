package com.easyfinance.income.application.command;

import java.util.List;

public record AssignIncomePeriodsCommand(Long accountId, List<Long> incomeIds, FinancialPeriodChoice financialPeriod) {
}
