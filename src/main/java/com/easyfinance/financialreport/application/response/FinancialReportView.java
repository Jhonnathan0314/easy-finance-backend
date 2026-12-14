package com.easyfinance.financialreport.application.response;

import com.easyfinance.financialflows.application.response.FlowViews;
import com.easyfinance.forecasts.application.response.ForecastViews;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record FinancialReportView(Metadata metadata, Filters filters, FlowViews.FinancialFlowsView economic,
                                  FlowViews.FinancialPositionView position, Map<String, Section> sections,
                                  ForecastViews.ForecastView forecast, List<Warning> warnings,
                                  String completeness, List<Source> sources) {
    public record Metadata(Long accountId, LocalDate from, LocalDate to, LocalDate asOf, Instant generatedAt,
                           String snapshotIsolation, String contractVersion) {}
    public record Filters(PeriodFilter period, Long participantId, Long categoryId, String categoryScope,
                          List<String> requestedSections, List<String> notApplicableSections) {}
    public record PeriodFilter(String periodType, Integer cycleStartDay, LocalDate resolvedFrom, LocalDate resolvedTo) {}
    public record Section(String status, String reason, Map<String, Object> totals, List<Map<String, Object>> rows,
                          List<Warning> warnings) {}
    public record Warning(String code, String message, Map<String, Object> details) {}
    public record Source(String id, String description, String confidence) {}
}
