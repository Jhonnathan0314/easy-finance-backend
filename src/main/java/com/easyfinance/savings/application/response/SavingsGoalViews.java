package com.easyfinance.savings.application.response;

import com.easyfinance.funds.application.response.FundViews.FundView;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class SavingsGoalViews {
    private SavingsGoalViews() {}

    public record SavingsGoalView(Long id, Long fundId, String purpose, String priority, String goalState,
                                  String achievement, boolean fulfilled, BigDecimal progress, FundView fund,
                                  List<Map<String, Object>> projects, Instant createdAt, Instant updatedAt,
                                  boolean replayed, Long version) {}

    public record GoalHistoryView(Long id, String changeType, String previousPurpose, String newPurpose,
                                  String previousPriority, String newPriority, String previousState,
                                  String newState, String reason, Instant changedAt, Long changedBy) {}
}
