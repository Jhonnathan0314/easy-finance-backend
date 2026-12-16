package com.easyfinance.budgets.application.port.out;

import com.easyfinance.budgets.domain.model.SubBudget;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;

public interface SubBudgetRepositoryPort {
    SubBudget save(SubBudget subBudget);

    Optional<SubBudget> findByAccountIdAndBudgetIdAndId(Long accountId, Long budgetId, Long subBudgetId);

    Optional<SubBudget> findDebtDerivedByAccountIdAndBudgetIdAndDebtId(Long accountId, Long budgetId, Long debtId);

    default Optional<SubBudget> findDebtDerivedActiveByAccountIdAndBudgetIdAndDebtId(Long accountId, Long budgetId, Long debtId) {
        return findDebtDerivedByAccountIdAndBudgetIdAndDebtId(accountId, budgetId, debtId)
                .filter(subBudget -> subBudget.status() == com.easyfinance.budgets.domain.model.SubBudgetStatus.ACTIVE);
    }

    List<SubBudget> findDebtDerivedActiveByAccountIdAndDebtId(Long accountId, Long debtId);

    List<SubBudget> findByAccountIdAndBudgetId(Long accountId, Long budgetId);

    default List<SubBudget> findEffectiveByAccountIdAndBudgetId(Long accountId, Long budgetId) {
        return findByAccountIdAndBudgetId(accountId, budgetId);
    }

    Optional<SubBudget> findActiveByAccountIdAndBudgetIdAndRecurringGroupId(Long accountId, Long budgetId, UUID recurringGroupId);

    Optional<SubBudget> findManualActiveByAccountIdAndBudgetIdAndCategoryIdAndParticipantIdAndName(Long accountId, Long budgetId, Long categoryId, Long participantId, String name);

    boolean existsActiveOverlappingCategory(Long accountId, Long budgetId, Long participantId, Long categoryId, CategoryBudgetScope scope, Long excludedSubBudgetId);
}
