package com.easyfinance.expenses.infrastructure.persistence;

import com.easyfinance.debts.infrastructure.persistence.jpa.DebtJpaEntity;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtPaymentJpaEntity;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtPaymentStatusJpa;
import com.easyfinance.debts.infrastructure.persistence.jpa.DebtStateJpa;
import com.easyfinance.expenses.domain.model.InstallmentFinancialState;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseJpaEntity;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseStatusJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseTypeJpa;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * EF-04: SQL (JPA Criteria) mirror of {@code InstallmentFinancialStateClassifier}. It resolves the derived financial
 * state in the database so the filter is applied BEFORE pagination (correct totals and pages).
 *
 * <p>Any change to the Java classifier MUST be reflected here; the equivalence matrix IT guards both sides.
 */
final class InstallmentFinancialStateSpecification {

    private InstallmentFinancialStateSpecification() {
    }

    /** Predicate for expenses whose derived state is any of the given states (INSTALLMENT expenses only). */
    static Predicate matchesAny(CriteriaBuilder cb, jakarta.persistence.criteria.CriteriaQuery<?> query, Root<ExpenseJpaEntity> expense, Collection<InstallmentFinancialState> states) {
        List<Predicate> alternatives = new ArrayList<>();
        for (InstallmentFinancialState state : states) {
            alternatives.add(matches(cb, query, expense, state));
        }
        return cb.and(
                cb.equal(expense.get("expenseType"), ExpenseTypeJpa.INSTALLMENT),
                cb.or(alternatives.toArray(Predicate[]::new))
        );
    }

    private static Predicate matches(CriteriaBuilder cb, jakarta.persistence.criteria.CriteriaQuery<?> query, Root<ExpenseJpaEntity> expense, InstallmentFinancialState state) {
        if (state == InstallmentFinancialState.REQUIRES_REVIEW) {
            return cb.or(
                    cb.not(cb.exists(debtSubquery(cb, query, expense, null))),
                    cb.exists(debtSubquery(cb, query, expense, Mode.INCONSISTENT))
            );
        }
        return cb.exists(debtSubquery(cb, query, expense, switch (state) {
            case NO_ACTIVE_OBLIGATION -> Mode.NO_ACTIVE_OBLIGATION;
            case SETTLED -> Mode.SETTLED;
            case PARTIALLY_PAID -> Mode.PARTIALLY_PAID;
            case PENDING -> Mode.PENDING;
            case REQUIRES_REVIEW -> throw new IllegalStateException();
        }));
    }

    private enum Mode { INCONSISTENT, NO_ACTIVE_OBLIGATION, SETTLED, PARTIALLY_PAID, PENDING }

    private static Subquery<Long> debtSubquery(CriteriaBuilder cb, jakarta.persistence.criteria.CriteriaQuery<?> query, Root<ExpenseJpaEntity> expense, Mode mode) {
        Subquery<Long> sub = query.subquery(Long.class);
        Root<DebtJpaEntity> debt = sub.from(DebtJpaEntity.class);
        sub.select(debt.get("id"));
        List<Predicate> where = new ArrayList<>();
        where.add(cb.equal(debt.get("accountId"), expense.get("accountId")));
        where.add(cb.equal(debt.get("originExpenseId"), expense.get("id")));
        if (mode != null) {
            Expression<BigDecimal> total = debt.get("totalAmount");
            Expression<BigDecimal> remaining = debt.get("remainingAmount");
            Expression<BigDecimal> capital = paymentSum(cb, sub, debt, "capitalAmount");
            Expression<BigDecimal> interest = paymentSum(cb, sub, debt, "interestAmount");
            Predicate inconsistent = inconsistent(cb, expense, debt, total, remaining, capital, interest);
            switch (mode) {
                case INCONSISTENT -> where.add(inconsistent);
                case NO_ACTIVE_OBLIGATION -> {
                    where.add(cb.not(inconsistent));
                    where.add(cb.equal(debt.get("state"), DebtStateJpa.CANCELLED));
                }
                case SETTLED -> {
                    where.add(cb.not(inconsistent));
                    where.add(cb.equal(debt.get("state"), DebtStateJpa.PAID));
                }
                case PARTIALLY_PAID -> {
                    where.add(cb.not(inconsistent));
                    where.add(cb.equal(debt.get("state"), DebtStateJpa.ACTIVE));
                    where.add(cb.greaterThan(capital, BigDecimal.ZERO));
                }
                case PENDING -> {
                    where.add(cb.not(inconsistent));
                    where.add(cb.equal(debt.get("state"), DebtStateJpa.ACTIVE));
                    where.add(cb.lessThanOrEqualTo(capital, BigDecimal.ZERO));
                }
            }
        }
        sub.where(where.toArray(Predicate[]::new));
        return sub;
    }

    private static Expression<BigDecimal> paymentSum(CriteriaBuilder cb, Subquery<Long> parent, Root<DebtJpaEntity> debt, String column) {
        Subquery<BigDecimal> sum = parent.subquery(BigDecimal.class);
        Root<DebtPaymentJpaEntity> payment = sum.from(DebtPaymentJpaEntity.class);
        sum.select(cb.coalesce(cb.sum(payment.<BigDecimal>get(column)), BigDecimal.ZERO));
        sum.where(
                cb.equal(payment.get("accountId"), debt.get("accountId")),
                cb.equal(payment.get("debtId"), debt.get("id")),
                cb.equal(payment.get("status"), DebtPaymentStatusJpa.ACTIVE)
        );
        return sum;
    }

    private static Predicate inconsistent(
            CriteriaBuilder cb,
            Root<ExpenseJpaEntity> expense,
            Root<DebtJpaEntity> debt,
            Expression<BigDecimal> total,
            Expression<BigDecimal> remaining,
            Expression<BigDecimal> capital,
            Expression<BigDecimal> interest
    ) {
        return cb.or(
                cb.notEqual(total, expense.<BigDecimal>get("amount")),
                cb.lessThan(capital, BigDecimal.ZERO),
                cb.greaterThan(capital, total),
                cb.lessThan(remaining, BigDecimal.ZERO),
                cb.notEqual(remaining, cb.diff(total, capital)),
                cb.lessThan(interest, BigDecimal.ZERO),
                cb.and(cb.equal(debt.get("state"), DebtStateJpa.PAID), cb.greaterThan(remaining, BigDecimal.ZERO)),
                cb.and(cb.equal(debt.get("state"), DebtStateJpa.ACTIVE), cb.equal(capital, total)),
                cb.and(cb.equal(expense.get("status"), ExpenseStatusJpa.CANCELLED), cb.notEqual(debt.get("state"), DebtStateJpa.CANCELLED))
        );
    }
}
