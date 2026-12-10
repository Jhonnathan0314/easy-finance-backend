package com.easyfinance.debts.application.command;

import com.easyfinance.debts.domain.model.DebtPaymentCashflowTreatment;

public record ReclassifyDebtPaymentCashflowTreatmentCommand(
        Long accountId,
        Long debtId,
        Long paymentId,
        DebtPaymentCashflowTreatment cashflowTreatment,
        String reason
) {
}
