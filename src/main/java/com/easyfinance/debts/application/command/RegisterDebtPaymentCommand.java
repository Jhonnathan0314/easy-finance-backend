package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;
import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record RegisterDebtPaymentCommand(
        Long accountId,
        Long participantId,
        Long debtId,
        DebtPaymentType paymentType,
        Money capitalAmount,
        Money interestAmount,
        LocalDate paymentDate,
        String notes,
        Boolean createExpense,
        Long categoryId,
        Long paymentMethodId,
        String expenseDescription,
        DebtPaymentCashflowTreatment cashflowTreatment,
        ReconcileExpenseRequestData reconcileExpense
) {
    public RegisterDebtPaymentCommand(
            Long accountId,
            Long participantId,
            Long debtId,
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription,
            DebtPaymentCashflowTreatment cashflowTreatment
    ) {
        this(accountId, participantId, debtId, paymentType, capitalAmount, interestAmount, paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription, cashflowTreatment, null);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long participantId,
            Long debtId,
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription
    ) {
        this(accountId, participantId, debtId, paymentType, capitalAmount, interestAmount, paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription, null);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long debtId,
            DebtPaymentType paymentType,
            Money amount,
            LocalDate paymentDate,
            String notes
    ) {
        this(accountId, null, debtId, paymentType, amount, Money.zeroCop(), paymentDate, notes, false, null, null, null);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long debtId,
            DebtPaymentType paymentType,
            Money amount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription
    ) {
        this(accountId, null, debtId, paymentType, amount, Money.zeroCop(), paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long debtId,
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription
    ) {
        this(accountId, null, debtId, paymentType, capitalAmount, interestAmount, paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long participantId,
            Long debtId,
            DebtPaymentType paymentType,
            Money amount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription
    ) {
        this(accountId, participantId, debtId, paymentType, amount, Money.zeroCop(), paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long debtId,
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription,
            DebtPaymentCashflowTreatment cashflowTreatment
    ) {
        this(accountId, null, debtId, paymentType, capitalAmount, interestAmount, paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription, cashflowTreatment);
    }

    public RegisterDebtPaymentCommand(
            Long accountId,
            Long debtId,
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            String notes,
            Boolean createExpense,
            Long categoryId,
            Long paymentMethodId,
            String expenseDescription,
            DebtPaymentCashflowTreatment cashflowTreatment,
            ReconcileExpenseRequestData reconcileExpense
    ) {
        this(accountId, null, debtId, paymentType, capitalAmount, interestAmount, paymentDate, notes, createExpense, categoryId, paymentMethodId, expenseDescription, cashflowTreatment, reconcileExpense);
    }

    /** Missing treatment keeps the legacy behavior: the payment is an additional cash outflow. */
    public DebtPaymentCashflowTreatment resolvedCashflowTreatment() {
        return cashflowTreatment == null ? DebtPaymentCashflowTreatment.CASH_OUTFLOW : cashflowTreatment;
    }

    public boolean shouldReconcileExpense() {
        return reconcileExpense != null;
    }

    public boolean shouldCreateExpense() {
        return Boolean.TRUE.equals(createExpense);
    }

    public Money totalAmount() {
        return capitalAmount.plus(interestAmount);
    }
}
