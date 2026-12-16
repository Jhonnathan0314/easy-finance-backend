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

    @Query(value = """
            select sb.* from sub_budgets sb
            join budgets b on b.account_id = sb.account_id and b.id = sb.budget_id
            where sb.account_id = :accountId and sb.budget_id = :budgetId
              and (sb.source_type <> 'DEBT_DERIVED' or exists (
                    select 1 from debts d
                    where d.account_id = sb.account_id and d.id = sb.debt_id
                      and (d.state <> 'PAID' or coalesce((select min(dp.payment_date) from debt_payments dp where dp.account_id=d.account_id and dp.debt_id=d.id and dp.status='ACTIVE' and (select coalesce(sum(dp2.capital_amount), 0) from debt_payments dp2 where dp2.account_id=d.account_id and dp2.debt_id=d.id and dp2.status='ACTIVE' and (dp2.payment_date < dp.payment_date or (dp2.payment_date = dp.payment_date and dp2.id <= dp.id))) >= d.total_amount), date '9999-12-31') >= b.period_start)
              ))
            order by sb.id
            """, nativeQuery = true)
    List<SubBudgetJpaEntity> findEffectiveByAccountIdAndBudgetId(@Param("accountId") Long accountId, @Param("budgetId") Long budgetId);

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

    @Query(value = "select sb from SubBudgetJpaEntity sb where sb.accountId=:accountId and sb.budgetId=:budgetId and sb.sourceType='MANUAL' and sb.status='ACTIVE' and ((sb.categoryId=:categoryId) or (sb.categoryId is null and :categoryId is null)) and ((sb.participantId=:participantId) or (sb.participantId is null and :participantId is null)) and lower(trim(sb.name))=lower(trim(:name))")
    Optional<SubBudgetJpaEntity> findManualActiveNormalized(@Param("accountId") Long accountId, @Param("budgetId") Long budgetId, @Param("categoryId") Long categoryId, @Param("participantId") Long participantId, @Param("name") String name);

    @Query(value = "select exists (select 1 from sub_budgets s where s.account_id=:accountId and s.budget_id=:budgetId and s.status='ACTIVE' and (:excludedId is null or s.id<>:excludedId) and ((s.participant_id is null and :participantId is null) or s.participant_id=:participantId) and ((:scope='DESCENDANTS' and exists (select 1 from categories c where c.account_id=:accountId and c.parent_category_id=:categoryId and c.id=s.category_id)) or (s.category_scope='DESCENDANTS' and exists (select 1 from categories c where c.account_id=:accountId and c.parent_category_id=s.category_id and c.id=:categoryId))))", nativeQuery = true)
    boolean existsActiveOverlappingCategory(@Param("accountId") Long accountId, @Param("budgetId") Long budgetId, @Param("participantId") Long participantId, @Param("categoryId") Long categoryId, @Param("scope") String scope, @Param("excludedId") Long excludedId);
}
