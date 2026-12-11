package com.easyfinance.budgets.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface SpringDataBudgetRepository extends JpaRepository<BudgetJpaEntity, Long>, JpaSpecificationExecutor<BudgetJpaEntity> {
    Optional<BudgetJpaEntity> findByAccountIdAndId(Long accountId, Long id);

    Optional<BudgetJpaEntity> findByAccountIdAndYearAndMonth(Long accountId, Integer year, Integer month);

    Optional<BudgetJpaEntity> findFirstByAccountIdAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqual(Long accountId, LocalDate start, LocalDate end);

    @Query("""
            SELECT b FROM BudgetJpaEntity b
            WHERE b.accountId = :accountId AND b.periodStart <= :end AND b.periodEnd >= :start
              AND b.id <> :excludeId
            ORDER BY b.periodStart
            """)
    List<BudgetJpaEntity> findOverlapping(@Param("accountId") Long accountId, @Param("start") LocalDate start, @Param("end") LocalDate end,
                                          @Param("excludeId") Long excludeId);

    @Query("""
            SELECT b FROM BudgetJpaEntity b
            WHERE b.accountId = :accountId AND (b.year > :year OR (b.year = :year AND b.month >= :month))
            ORDER BY b.year, b.month
            """)
    List<BudgetJpaEntity> findFromLabel(@Param("accountId") Long accountId, @Param("year") Integer year, @Param("month") Integer month);

    @Query(value = """
            INSERT INTO budgets (account_id, year, month, name, status, period_type, period_start, period_end)
            VALUES (:accountId, :year, :month, :name, 'ACTIVE', :periodType, :periodStart, :periodEnd)
            ON CONFLICT (account_id, year, month)
            DO UPDATE SET name = budgets.name
            RETURNING *
            """, nativeQuery = true)
    BudgetJpaEntity upsertBudget(
            @Param("accountId") Long accountId,
            @Param("year") Integer year,
            @Param("month") Integer month,
            @Param("name") String name,
            @Param("periodType") String periodType,
            @Param("periodStart") LocalDate periodStart,
            @Param("periodEnd") LocalDate periodEnd
    );
}
