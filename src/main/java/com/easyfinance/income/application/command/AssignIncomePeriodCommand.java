package com.easyfinance.income.application.command;

public record AssignIncomePeriodCommand(Long accountId, Long incomeId, FinancialPeriodChoice financialPeriod) {
}
