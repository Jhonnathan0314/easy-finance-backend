package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

public record UpdateDebtPaymentCommand(
        Long accountId,
        Long debtId,
        Long paymentId,
        DebtPaymentType paymentType,
        Money capitalAmount,
        Money interestAmount,
        LocalDate paymentDate,
        String notes,
        Long paymentMethodId,
        String expenseDescription,
        String paymentMethodAction
) {
    public UpdateDebtPaymentCommand(Long accountId, Long debtId, Long paymentId, DebtPaymentType paymentType,
                                    Money capitalAmount, Money interestAmount, LocalDate paymentDate, String notes) {
        this(accountId, debtId, paymentId, paymentType, capitalAmount, interestAmount, paymentDate, notes, null, null, null);
    }

    public UpdateDebtPaymentCommand(Long accountId, Long debtId, Long paymentId, DebtPaymentType paymentType,
                                    Money capitalAmount, Money interestAmount, LocalDate paymentDate, String notes,
                                    Long paymentMethodId, String expenseDescription) {
        this(accountId, debtId, paymentId, paymentType, capitalAmount, interestAmount, paymentDate, notes, paymentMethodId, expenseDescription, null);
    }

    public String resolvedPaymentMethodAction() {
        if (paymentMethodAction == null || paymentMethodAction.isBlank()) {
            return paymentMethodId == null ? "KEEP" : "CHANGE";
        }
        return paymentMethodAction.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
