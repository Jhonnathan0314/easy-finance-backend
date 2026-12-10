package com.easyfinance.expenses.infrastructure.mapper;

import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpensePaymentState;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.ExpenseReconciliation;
import com.easyfinance.expenses.domain.model.ExpenseSourceType;
import com.easyfinance.expenses.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseJpaEntity;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpensePaymentStateJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseSourceTypeJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseStatusJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ExpenseTypeJpa;
import com.easyfinance.expenses.infrastructure.persistence.jpa.ReconciliationDifferenceTreatmentJpa;
import com.easyfinance.shared.domain.CurrencyCode;
import com.easyfinance.shared.domain.Money;

public class ExpensePersistenceMapper {

    public Expense toDomain(ExpenseJpaEntity entity) {
        return Expense.restore(
                entity.getId(),
                entity.getAccountId(),
                entity.getCategoryId(),
                entity.getPaymentMethodId(),
                entity.getParticipantId(),
                entity.getDescription(),
                new Money(entity.getAmount(), CurrencyCode.valueOf(entity.getCurrency())),
                entity.getExpenseDate(),
                ExpensePaymentState.valueOf(entity.getPaymentState().name()),
                ExpenseStatus.valueOf(entity.getStatus().name()),
                ExpenseType.valueOf(entity.getExpenseType().name()),
                entity.getSourceType() == null ? ExpenseSourceType.MANUAL : ExpenseSourceType.valueOf(entity.getSourceType().name()),
                entity.getSourceDebtPaymentId(),
                entity.getSourceDebtId(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                toReconciliation(entity)
        );
    }

    private static ExpenseReconciliation toReconciliation(ExpenseJpaEntity entity) {
        if (entity.getReconciledDebtPaymentId() == null) {
            return null;
        }
        return new ExpenseReconciliation(
                entity.getReconciledDebtPaymentId(),
                ReconciliationDifferenceTreatment.valueOf(entity.getReconciliationDifferenceTreatment().name()),
                entity.getReconciledAt(),
                entity.getReconciledBy()
        );
    }

    /** Writes ONLY the reconciliation columns; regular saves never touch them (see copyToEntity). */
    public void copyReconciliationToEntity(Expense expense, ExpenseJpaEntity entity) {
        ExpenseReconciliation reconciliation = expense.reconciliation();
        entity.setReconciledDebtPaymentId(reconciliation == null ? null : reconciliation.debtPaymentId());
        entity.setReconciliationDifferenceTreatment(reconciliation == null ? null : ReconciliationDifferenceTreatmentJpa.valueOf(reconciliation.differenceTreatment().name()));
        entity.setReconciledAt(reconciliation == null ? null : reconciliation.reconciledAt());
        entity.setReconciledBy(reconciliation == null ? null : reconciliation.reconciledBy());
    }

    public ExpenseJpaEntity toEntity(Expense expense) {
        ExpenseJpaEntity entity = new ExpenseJpaEntity();
        copyToEntity(expense, entity);
        return entity;
    }

    public void copyToEntity(Expense expense, ExpenseJpaEntity entity) {
        entity.setId(expense.id());
        entity.setAccountId(expense.accountId());
        entity.setCategoryId(expense.categoryId());
        entity.setPaymentMethodId(expense.paymentMethodId());
        entity.setParticipantId(expense.participantId());
        entity.setDescription(expense.description());
        entity.setAmount(expense.amount().amount());
        entity.setCurrency(expense.amount().currency().name());
        entity.setExpenseDate(expense.expenseDate());
        entity.setPaymentState(ExpensePaymentStateJpa.valueOf(expense.paymentState().name()));
        entity.setStatus(ExpenseStatusJpa.valueOf(expense.status().name()));
        entity.setExpenseType(ExpenseTypeJpa.valueOf(expense.expenseType().name()));
        entity.setSourceType(ExpenseSourceTypeJpa.valueOf(expense.sourceType().name()));
        entity.setSourceDebtPaymentId(expense.sourceDebtPaymentId());
        entity.setSourceDebtId(expense.sourceDebtId());
    }
}
