package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.DebtPaymentType;
import com.easyfinance.debts.domain.model.ReconciliationDifferenceTreatment;
import com.easyfinance.shared.domain.Money;

import java.time.LocalDate;

/** Preview for an existing payment (paymentId set) or for a payment that is not registered yet (proposedPayment set). */
public record ReconciliationPreviewCommand(
        Long accountId,
        Long debtId,
        Long paymentId,
        Long expenseId,
        ReconciliationDifferenceTreatment differenceTreatment,
        ProposedPayment proposedPayment
) {
    public record ProposedPayment(
            DebtPaymentType paymentType,
            Money capitalAmount,
            Money interestAmount,
            LocalDate paymentDate,
            Long participantId
    ) {
    }
}
