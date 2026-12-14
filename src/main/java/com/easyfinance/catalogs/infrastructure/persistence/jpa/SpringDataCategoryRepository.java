package com.easyfinance.catalogs.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataCategoryRepository extends JpaRepository<CategoryJpaEntity, Long>, JpaSpecificationExecutor<CategoryJpaEntity> {

    Optional<CategoryJpaEntity> findByAccountIdAndId(Long accountId, Long id);

    List<CategoryJpaEntity> findByAccountIdAndNormalizedName(Long accountId, String normalizedName);

    Optional<CategoryJpaEntity> findByAccountIdAndTypeAndNormalizedName(Long accountId, CategoryTypeJpa type, String normalizedName);

    List<CategoryJpaEntity> findByAccountIdAndTypeAndStatusOrderByNameAsc(Long accountId, CategoryTypeJpa type, CatalogStatusJpa status);

    boolean existsByAccountIdAndTypeAndNormalizedNameAndStatus(Long accountId, CategoryTypeJpa type, String normalizedName, CatalogStatusJpa status);

    boolean existsByAccountIdAndTypeAndNormalizedNameAndStatusAndIdNot(
            Long accountId,
            CategoryTypeJpa type,
            String normalizedName,
            CatalogStatusJpa status,
            Long id
    );

    boolean existsByAccountIdAndParentCategoryIdAndStatus(Long accountId, Long parentCategoryId, CatalogStatusJpa status);

    boolean existsByAccountIdAndParentCategoryId(Long accountId, Long parentCategoryId);

    boolean existsByAccountIdAndParentCategoryIdAndStatusAndIdNot(Long accountId, Long parentCategoryId, CatalogStatusJpa status, Long id);

    boolean existsByAccountIdAndParentCategoryIdAndStatusAndType(Long accountId, Long parentCategoryId, CatalogStatusJpa status, CategoryTypeJpa type);

    @Query("select count(c) > 0 from CategoryJpaEntity c where c.accountId = :accountId and ((:parentId is null and c.parentCategoryId is null) or c.parentCategoryId = :parentId) and c.type = :type and c.normalizedName = :name and c.status = :status")
    boolean existsActiveSibling(@Param("accountId") Long accountId, @Param("parentId") Long parentId, @Param("type") CategoryTypeJpa type, @Param("name") String name, @Param("status") CatalogStatusJpa status);

    @Query("select count(c) > 0 from CategoryJpaEntity c where c.accountId = :accountId and ((:parentId is null and c.parentCategoryId is null) or c.parentCategoryId = :parentId) and c.type = :type and c.normalizedName = :name and c.status = :status and c.id <> :id")
    boolean existsActiveSiblingExcept(@Param("accountId") Long accountId, @Param("parentId") Long parentId, @Param("type") CategoryTypeJpa type, @Param("name") String name, @Param("status") CatalogStatusJpa status, @Param("id") Long id);

    @Query(value = "select case when exists (select 1 from expenses e where e.account_id = :accountId and e.category_id = :categoryId) or exists (select 1 from incomes i where i.account_id = :accountId and i.category_id = :categoryId) or exists (select 1 from sub_budgets s where s.account_id = :accountId and s.category_id = :categoryId) then true else false end", nativeQuery = true)
    boolean hasFinancialUse(@Param("accountId") Long accountId, @Param("categoryId") Long categoryId);

    @Query(value = "select exists (select 1 from sub_budgets s where s.account_id = :accountId and s.category_id = :categoryId and s.status = 'ACTIVE' and s.category_scope = 'DESCENDANTS')", nativeQuery = true)
    boolean hasActiveDescendantBudget(@Param("accountId") Long accountId, @Param("categoryId") Long categoryId);
}
