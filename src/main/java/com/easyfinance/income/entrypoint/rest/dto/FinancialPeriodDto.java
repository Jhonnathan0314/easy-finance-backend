package com.easyfinance.income.entrypoint.rest.dto;

import com.easyfinance.income.application.command.FinancialPeriodChoice;
import com.easyfinance.shared.domain.BusinessRuleViolationException;

/** {@code mode}: AUTO (clears the assignment) or EXPLICIT (requires the closing-month label year and month). */
public record FinancialPeriodDto(String mode, Integer year, Integer month) {

    public FinancialPeriodChoice toChoice() {
        if ("AUTO".equals(mode)) {
            if (year != null || month != null) {
                throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "An automatic period cannot carry a year and month.");
            }
            return FinancialPeriodChoice.AUTO;
        }
        if ("EXPLICIT".equals(mode)) {
            if (year == null || month == null) {
                throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "An explicit period requires year and month.");
            }
            return FinancialPeriodChoice.explicit(year, month);
        }
        throw new BusinessRuleViolationException("INCOME_PERIOD_INVALID", "Period mode must be AUTO or EXPLICIT.");
    }
}
