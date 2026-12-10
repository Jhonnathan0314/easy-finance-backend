package com.easyfinance.expenses.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpringDataExpenseRepository extends JpaRepository<ExpenseJpaEntity, Long>, JpaSpecificationExecutor<ExpenseJpaEntity> {

    Optional<ExpenseJpaEntity> findByAccountIdAndId(Long accountId, Long id);

    Optional<ExpenseJpaEntity> findFirstByAccountIdAndSourceDebtPaymentIdAndStatus(Long accountId, Long sourceDebtPaymentId, ExpenseStatusJpa status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ExpenseJpaEntity e where e.accountId = :accountId and e.id = :id")
    Optional<ExpenseJpaEntity> findByAccountIdAndIdForUpdate(@Param("accountId") Long accountId, @Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ExpenseJpaEntity e where e.accountId = :accountId and e.id in :ids order by e.id")
    List<ExpenseJpaEntity> lockAllByAccountIdAndIdIn(@Param("accountId") Long accountId, @Param("ids") List<Long> ids);

    Optional<ExpenseJpaEntity> findByAccountIdAndReconciledDebtPaymentId(Long accountId, Long reconciledDebtPaymentId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM expenses e
                JOIN debt_payments p ON p.account_id = e.account_id AND p.id = e.reconciled_debt_payment_id
                WHERE e.account_id = :accountId AND p.debt_id = :debtId
            )
            """, nativeQuery = true)
    boolean existsReconciledByDebtId(@Param("accountId") Long accountId, @Param("debtId") Long debtId);

    boolean existsByAccountIdAndSourceDebtPaymentIdAndStatus(Long accountId, Long sourceDebtPaymentId, ExpenseStatusJpa status);
}
