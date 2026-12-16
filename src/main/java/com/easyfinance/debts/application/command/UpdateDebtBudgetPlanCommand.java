package com.easyfinance.debts.application.command;

public record UpdateDebtBudgetPlanCommand(Long accountId, Long debtId, boolean includeInBudget, Long budgetCategoryId) { }
