package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.command.ReclassifyDebtPaymentCashflowTreatmentCommand;
import com.easyfinance.debts.application.response.DebtPaymentResponse;

public interface ReclassifyDebtPaymentCashflowTreatmentPort {

    DebtPaymentResponse reclassifyCashflowTreatment(ReclassifyDebtPaymentCashflowTreatmentCommand command);
}
