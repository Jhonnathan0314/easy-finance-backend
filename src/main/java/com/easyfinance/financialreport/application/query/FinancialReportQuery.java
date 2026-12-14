package com.easyfinance.financialreport.application.query;

import com.easyfinance.periods.domain.PeriodType;
import java.time.LocalDate;
import java.util.List;

public record FinancialReportQuery(Long accountId, LocalDate from, LocalDate to, LocalDate asOf,
                                   PeriodType periodType, Integer cycleStartDay, Long participantId,
                                   Long categoryId, String categoryScope, List<String> sections,
                                   Boolean includeForecast, String forecastScenario, Integer forecastHorizon,
                                   PeriodType forecastPeriodType, Integer forecastCycleStartDay) {
    public List<String> effectiveSections() {
        return sections == null || sections.isEmpty() ? List.of("ECONOMIC", "CASH", "POSITION", "CATEGORIES", "BUDGETS", "DEBTS", "RECEIVABLES", "CARDS", "FUNDS_GOALS", "GOALS", "PROJECTS", "ASSETS") : sections;
    }
}
