package com.easyfinance.debts.entrypoint.rest.dto;

public record UpdateDebtBudgetPlanRequest(boolean includeInBudget, Long budgetCategoryId) { }
