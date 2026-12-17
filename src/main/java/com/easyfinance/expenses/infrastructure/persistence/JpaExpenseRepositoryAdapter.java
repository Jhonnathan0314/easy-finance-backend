package com.easyfinance.expenses.infrastructure.persistence;

import com.easyfinance.expenses.application.port.out.ExpenseRepositoryPort;
import com.easyfinance.expenses.application.query.CreditCardClosingQuery;
import com.easyfinance.expenses.application.query.ListExpensesQuery;
import com.easyfinance.expenses.application.response.PageResponse;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.infrastructure.mapper.ExpensePersistenceMapper;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseJpaEntity;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpensePaymentStateJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseSourceTypeJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseStatusJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseTypeJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.SpringDataExpenseRepository;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtJpaEntity;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtPaymentJpaEntity;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Repository
public class JpaExpenseRepositoryAdapter implements ExpenseRepositoryPort {

    private final SpringDataExpenseRepository repository;
    private final ExpensePersistenceMapper mapper = new ExpensePersistenceMapper();

    public JpaExpenseRepositoryAdapter(SpringDataExpenseRepository repository) {
        this.repository = repository;
    }

    @Override
    public Expense save(Expense expense) {
        ExpenseJpaEntity entity = expense.id() == null
                ? mapper.toEntity(expense)
                : repository.findByAccountIdAndId(expense.accountId(), expense.id())
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        if (expense.id() != null) {
            mapper.copyToEntity(expense, entity);
        }
        return mapper.toDomain(repository.saveAndFlush(entity));
    }

    @Override
    public List<Expense> saveAll(List<Expense> expenses) {
        return expenses.stream().map(this::save).toList();
    }

    @Override
    public Optional<Expense> findByAccountIdAndId(Long accountId, Long expenseId) {
        return repository.findByAccountIdAndId(accountId, expenseId).map(mapper::toDomain);
    }

    @Override
    public PageResponse<Expense> findAll(ListExpensesQuery query) {
        var page = repository.findAll(specification(query), PageRequest.of(query.pageQuery().page(), query.pageQuery().size(), ExpenseSort.from(query.sort())));
        return new PageResponse<>(
                page.getContent().stream().map(mapper::toDomain).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages()
        );
    }

    @Override
    public boolean existsActiveBySourceDebtPaymentId(Long accountId, Long debtPaymentId) {
        return repository.existsByAccountIdAndSourceDebtPaymentIdAndStatus(accountId, debtPaymentId, ExpenseStatusJpa.ACTIVE);
    }

    @Override
    public Optional<Expense> findActiveBySourceDebtPaymentId(Long accountId, Long debtPaymentId) {
        return repository.findFirstByAccountIdAndSourceDebtPaymentIdAndStatus(accountId, debtPaymentId, ExpenseStatusJpa.ACTIVE)
                .map(mapper::toDomain);
    }

    @Override
    public List<Expense> findEligibleForClosing(CreditCardClosingQuery query) {
        Specification<ExpenseJpaEntity> spec = closingSpecification(query);
        return repository.findAll(spec).stream().map(mapper::toDomain).toList();
    }

    @Override
    public List<Expense> findEligibleForClosingForUpdate(CreditCardClosingQuery query, List<Long> candidateIds) {
        if (candidateIds == null || candidateIds.isEmpty()) {
            return List.of();
        }
        // 1) take the row locks (ordered by id); this waits for any concurrent writer to commit.
        repository.lockAllByAccountIdAndIdIn(query.accountId(), candidateIds);
        // 2) re-evaluate eligibility against the now-committed state (READ COMMITTED sees concurrent commits).
        Specification<ExpenseJpaEntity> spec = closingSpecification(query)
                .and((root, criteriaQuery, builder) -> root.get("id").in(candidateIds));
        return repository.findAll(spec).stream().map(mapper::toDomain).toList();
    }

    @Override
    public Optional<Expense> findByAccountIdAndIdForUpdate(Long accountId, Long expenseId) {
        return repository.findByAccountIdAndIdForUpdate(accountId, expenseId).map(mapper::toDomain);
    }

    @Override
    public Optional<Expense> findByReconciledDebtPaymentId(Long accountId, Long debtPaymentId) {
        return repository.findByAccountIdAndReconciledDebtPaymentId(accountId, debtPaymentId).map(mapper::toDomain);
    }

    @Override
    public boolean existsReconciledByDebtId(Long accountId, Long debtId) {
        return repository.existsReconciledByDebtId(accountId, debtId);
    }

    @Override
    public List<Expense> findReconciliationCandidates(Long accountId, LocalDate from, LocalDate to, int limit) {
        Specification<ExpenseJpaEntity> spec = (root, criteriaQuery, builder) -> builder.and(
                builder.equal(root.get("accountId"), accountId),
                builder.equal(root.get("status"), ExpenseStatusJpa.ACTIVE),
                builder.notEqual(root.get("sourceType"), ExpenseSourceTypeJpa.DEBT_PAYMENT),
                builder.greaterThanOrEqualTo(root.get("expenseDate"), from),
                builder.lessThanOrEqualTo(root.get("expenseDate"), to)
        );
        return repository.findAll(spec, PageRequest.of(0, limit, Sort.by(Sort.Order.asc("expenseDate"), Sort.Order.asc("id"))))
                .getContent().stream().map(mapper::toDomain).toList();
    }

    @Override
    public Expense saveReconciliation(Expense expense) {
        ExpenseJpaEntity entity = repository.findByAccountIdAndId(expense.accountId(), expense.id())
                .orElseThrow(() -> new NotFoundException("EXPENSE_NOT_FOUND", "Expense was not found."));
        mapper.copyReconciliationToEntity(expense, entity);
        try {
            return mapper.toDomain(repository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException ex) {
            // Only the known reconciliation conflict is mapped to 409; any other violation keeps propagating.
            if (violatesConstraint(ex, UNIQUE_RECONCILED_PAYMENT_CONSTRAINT)) {
                throw new ConflictException(
                        "DEBT_PAYMENT_ALREADY_RECONCILED",
                        "The debt payment is already reconciled with another expense.",
                        ex
                );
            }
            throw ex;
        }
    }

    private static final String UNIQUE_RECONCILED_PAYMENT_CONSTRAINT = "uq_expenses_reconciled_debt_payment";

    private static boolean violatesConstraint(Throwable ex, String constraintName) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException hibernate
                    && constraintName.equalsIgnoreCase(hibernate.getConstraintName())) {
                return true;
            }
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())
                    && sql.getMessage() != null && sql.getMessage().contains(constraintName)) {
                return true;
            }
        }
        return false;
    }

    private static List<ExpensePaymentStateJpa> closingSourceStates(CreditCardClosingQuery query) {
        return query.targetState() == ExpensePaymentState.IN_POCKET
                ? List.of(ExpensePaymentStateJpa.PENDING, ExpensePaymentStateJpa.PARTIAL)
                : List.of(ExpensePaymentStateJpa.PENDING, ExpensePaymentStateJpa.PARTIAL, ExpensePaymentStateJpa.IN_POCKET);
    }

    private static Specification<ExpenseJpaEntity> closingSpecification(CreditCardClosingQuery query) {
        return (root, criteriaQuery, builder) -> {
            var predicate = builder.and(
                    builder.equal(root.get("accountId"), query.accountId()),
                    builder.equal(root.get("paymentMethodId"), query.paymentMethodId()),
                    builder.equal(root.get("status"), ExpenseStatusJpa.ACTIVE),
                    builder.equal(root.get("expenseType"), ExpenseTypeJpa.SIMPLE),
                    builder.notEqual(root.get("sourceType"), ExpenseSourceTypeJpa.DEBT_PAYMENT),
                    root.get("paymentState").in(closingSourceStates(query)),
                    builder.isNull(root.get("reconciledDebtPaymentId")),
                    builder.greaterThanOrEqualTo(root.get("expenseDate"), query.from()),
                    builder.lessThanOrEqualTo(root.get("expenseDate"), query.to())
            );
            if (query.categoryIds() != null) {
                predicate = builder.and(predicate, root.get("categoryId").in(query.categoryIds()));
            }
            return predicate;
        };
    }

    private static Specification<ExpenseJpaEntity> specification(ListExpensesQuery query) {
        return (root, criteriaQuery, builder) -> {
            var predicate = builder.equal(root.get("accountId"), query.accountId());
            // Explicit status wins; includeCancelled=true without status lists ACTIVE and CANCELLED; default stays ACTIVE.
            if (query.status() != null || !Boolean.TRUE.equals(query.includeCancelled())) {
                ExpenseStatus status = query.status() == null ? ExpenseStatus.ACTIVE : query.status();
                predicate = builder.and(predicate, builder.equal(root.get("status"), ExpenseStatusJpa.valueOf(status.name())));
            }
            if (query.from() != null) {
                predicate = builder.and(predicate, builder.greaterThanOrEqualTo(root.get("expenseDate"), query.from()));
            }
            if (query.to() != null) {
                predicate = builder.and(predicate, builder.lessThanOrEqualTo(root.get("expenseDate"), query.to()));
            }
            if (query.categoryIds() != null) {
                predicate = builder.and(predicate, root.get("categoryId").in(query.categoryIds()));
            }
            if (query.paymentMethodIds() != null) {
                predicate = builder.and(predicate, root.get("paymentMethodId").in(query.paymentMethodIds()));
            }
            if (query.participantId() != null) {
                predicate = builder.and(predicate, builder.equal(root.get("participantId"), query.participantId()));
            }
            if (query.paymentState() != null) {
                predicate = builder.and(predicate, builder.equal(root.get("paymentState"), ExpensePaymentStateJpa.valueOf(query.paymentState().name())));
            }
            if (query.expenseType() != null) {
                predicate = builder.and(predicate, builder.equal(root.get("expenseType"), ExpenseTypeJpa.valueOf(query.expenseType().name())));
            }
            if (query.search() != null) {
                String searchPattern = likePattern(query.search());
                var associatedDescription = criteriaQuery.subquery(Long.class);
                var associated = associatedDescription.from(ExpenseJpaEntity.class);
                associatedDescription.select(associated.get("id"));
                associatedDescription.where(
                        builder.equal(associated.get("accountId"), root.get("accountId")),
                        builder.equal(associated.get("status"), ExpenseStatusJpa.ACTIVE),
                        builder.like(builder.lower(associated.get("description")), searchPattern, '\\'),
                        builder.or(
                                builder.and(root.get("sourceDebtPaymentId").isNotNull(),
                                        builder.equal(associated.get("reconciledDebtPaymentId"), root.get("sourceDebtPaymentId"))),
                                builder.and(root.get("reconciledDebtPaymentId").isNotNull(),
                                        builder.equal(associated.get("sourceDebtPaymentId"), root.get("reconciledDebtPaymentId")))
                        )
                );

                var debtName = criteriaQuery.subquery(Long.class);
                var payment = debtName.from(DebtPaymentJpaEntity.class);
                var debt = debtName.from(DebtJpaEntity.class);
                debtName.select(debt.get("id"));
                debtName.where(
                        builder.equal(payment.get("accountId"), root.get("accountId")),
                        builder.equal(debt.get("accountId"), root.get("accountId")),
                        builder.equal(payment.get("debtId"), debt.get("id")),
                        builder.or(
                                builder.and(root.get("sourceDebtPaymentId").isNotNull(),
                                        builder.equal(payment.get("id"), root.get("sourceDebtPaymentId"))),
                                builder.and(root.get("reconciledDebtPaymentId").isNotNull(),
                                        builder.equal(payment.get("id"), root.get("reconciledDebtPaymentId")))
                        ),
                        builder.like(builder.lower(debt.get("name")), searchPattern, '\\')
                );
                predicate = builder.and(predicate, builder.or(
                        builder.like(builder.lower(root.get("description")), searchPattern, '\\'),
                        builder.exists(associatedDescription),
                        builder.exists(debtName)
                ));
            }
            if (query.financialStates() != null) {
                predicate = builder.and(predicate, InstallmentFinancialStateSpecification.matchesAny(builder, criteriaQuery, root, query.financialStates()));
            }
            if (query.debtPaymentOrigin() != null) {
                predicate = query.debtPaymentOrigin()
                        ? builder.and(predicate, builder.equal(root.get("sourceType"), ExpenseSourceTypeJpa.DEBT_PAYMENT))
                        : builder.and(predicate, builder.notEqual(root.get("sourceType"), ExpenseSourceTypeJpa.DEBT_PAYMENT));
            } else {
                // A reconciled payment has two persisted representations: the original expense and the
                // technical DEBT_PAYMENT expense. The original is the canonical row for user-facing lists.
                // Do this in the SQL specification (before pagination/counts), rather than deduplicating in
                // memory, so totals, filters and exports use the same representation.
                var reconciledOriginal = criteriaQuery.subquery(Long.class);
                var original = reconciledOriginal.from(ExpenseJpaEntity.class);
                reconciledOriginal.select(original.get("id"));
                reconciledOriginal.where(
                        builder.equal(original.get("accountId"), root.get("accountId")),
                        builder.equal(original.get("reconciledDebtPaymentId"), root.get("sourceDebtPaymentId")),
                        builder.equal(original.get("status"), ExpenseStatusJpa.ACTIVE)
                );
                predicate = builder.and(predicate, builder.or(
                        builder.notEqual(root.get("sourceType"), ExpenseSourceTypeJpa.DEBT_PAYMENT),
                        builder.not(builder.exists(reconciledOriginal))
                ));
            }
            return predicate;
        };
    }

    private static String likePattern(String search) {
        return "%" + escapeLike(search.toLowerCase(Locale.ROOT)) + "%";
    }

    private static String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
