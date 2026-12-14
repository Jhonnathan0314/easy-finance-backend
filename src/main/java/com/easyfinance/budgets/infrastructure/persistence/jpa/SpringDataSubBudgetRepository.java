package com.easyfinance.budgets.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataSubBudgetRepository extends JpaRepository<SubBudgetJpaEntity, Long> {
    Optional<SubBudgetJpaEntity> findByAccountIdAndBudgetIdAndId(Long accountId, Long budgetId, Long id);

    Optional<SubBudgetJpaEntity> findByAccountIdAndBudgetIdAndSourceTypeAndDebtId(Long accountId, Long budgetId, SubBudgetSourceTypeJpa sourceType, Long debtId);

    List<SubBudgetJpaEntity> findByAccountIdAndDebtIdAndSourceTypeAndStatusOrderByBudgetIdAscIdAsc(
            Long accountId,
            Long debtId,
            SubBudgetSourceTypeJpa sourceType,
            SubBudgetStatusJpa status
    );

    List<SubBudgetJpaEntity> findByAccountIdAndBudgetIdOrderByIdAsc(Long accountId, Long budgetId);

    Optional<SubBudgetJpaEntity> findByAccountIdAndBudgetIdAndRecurringGroupIdAndStatus(
            Long accountId,
            Long budgetId,
            UUID recurringGroupId,
            SubBudgetStatusJpa status
    );

    Optional<SubBudgetJpaEntity> findByAccountIdAndBudgetIdAndSourceTypeAndStatusAndCategoryIdAndParticipantIdAndName(
            Long accountId,
            Long budgetId,
            SubBudgetSourceTypeJpa sourceType,
            SubBudgetStatusJpa status,
            Long categoryId,
            Long participantId,
            String name
    );

    @Query(value = "select exists (select 1 from sub_budgets s where s.account_id=:accountId and s.budget_id=:budgetId and s.status='ACTIVE' and (:excludedId is null or s.id<>:excludedId) and ((s.participant_id is null and :participantId is null) or s.participant_id=:participantId) and (s.category_id=:categoryId or (:scope='DESCENDANTS' and exists (select 1 from categories c where c.account_id=:accountId and c.parent_category_id=:categoryId and c.id=s.category_id)) or (s.category_scope='DESCENDANTS' and exists (select 1 from categories c where c.account_id=:accountId and c.parent_category_id=s.category_id and c.id=:categoryId))))", nativeQuery = true)
    boolean existsActiveOverlappingCategory(@Param("accountId") Long accountId, @Param("budgetId") Long budgetId, @Param("participantId") Long participantId, @Param("categoryId") Long categoryId, @Param("scope") String scope, @Param("excludedId") Long excludedId);
}
