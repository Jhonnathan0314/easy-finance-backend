package com.easyfinance.budgets.application.port.out;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

public interface BudgetExpenseExecutionQueryPort {
    Map<Long, BigDecimal> sumManualExecutionByCategory(Long accountId, LocalDate from, LocalDate to, List<Long> categoryIds);

    default Map<Long, BigDecimal> sumManualExecutionByCategoryScope(Long accountId, LocalDate from, LocalDate to, List<CategoryScopeKey> keys) {
        return sumManualExecutionByCategory(accountId, from, to, keys.stream().map(CategoryScopeKey::categoryId).toList());
    }

    Map<CategoryParticipantKey, BigDecimal> sumManualExecutionByCategoryAndParticipant(
            Long accountId,
            LocalDate from,
            LocalDate to,
            List<CategoryParticipantKey> keys
    );

    default Map<CategoryParticipantKey, BigDecimal> sumManualExecutionByCategoryParticipantScope(Long accountId, LocalDate from, LocalDate to, List<CategoryParticipantScopeKey> keys) {
        return sumManualExecutionByCategoryAndParticipant(accountId, from, to, keys.stream().map(key -> new CategoryParticipantKey(key.categoryId(), key.participantId())).toList());
    }

    record CategoryParticipantKey(Long categoryId, Long participantId) {
    }

    record CategoryScopeKey(Long categoryId, CategoryBudgetScope scope) { }

    record CategoryParticipantScopeKey(Long categoryId, Long participantId, CategoryBudgetScope scope) { }
}
