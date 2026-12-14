package com.easyfinance.alerts.application.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;

public final class AlertViews {
    private AlertViews() {}
    public record AlertView(Long id, String kind, String sourceType, Long sourceId, String severity, String basis,
                            String title, String details, Instant dueAt, String state, Long participantId, String dedupKey) {}
    public record RecurrenceRuleView(Long id, String kind, String description, BigDecimal amount, String currency,
                                     Long participantId, Long categoryId, Long paymentMethodId, Long financialAccountId,
                                     String frequency, String daySpec, LocalDate startOn, LocalDate endOn, String state, Long version) {}
    public record OccurrenceView(Long id, Long ruleId, String occurrenceKey, LocalDate scheduledOn, BigDecimal amount,
                                 String state, Long linkedRecordId) {}
    public record AlertPreferencesView(boolean enabled, int dueDaysBefore, BigDecimal budgetThresholdPercent,
                                       BigDecimal budgetThresholdAmount, String digestFrequency) {}
    public record Page<T>(List<T> items, long total, int page, int size) {}
}
