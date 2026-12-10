package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.command.ReconcileDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.command.ReconciliationPreviewCommand;
import com.easyfinance.debts.application.command.UnlinkDebtPaymentExpenseCommand;
import com.easyfinance.debts.application.response.DebtPaymentReconciliationResponse;
import com.easyfinance.debts.application.response.ReconciliationCandidatesResponse;
import com.easyfinance.debts.application.response.ReconciliationDuplicateCheckResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;

import java.math.BigDecimal;
import java.time.LocalDate;

public interface DebtPaymentReconciliationPort {

    ReconciliationCandidatesResponse findCandidates(Long accountId, Long debtId, Long paymentId, LocalDate from, LocalDate to);

    /** Candidates for a payment that is not persisted yet; shares the eligibility service with {@link #findCandidates}. */
    ReconciliationCandidatesResponse findCandidatesForProposedPayment(Long accountId, Long debtId, ReconciliationPreviewCommand.ProposedPayment proposed, LocalDate from, LocalDate to);

    ReconciliationPreviewResponse preview(ReconciliationPreviewCommand command);

    DebtPaymentReconciliationResponse reconcile(ReconcileDebtPaymentExpenseCommand command);

    DebtPaymentReconciliationResponse getReconciliation(Long accountId, Long debtId, Long paymentId);

    void unlink(UnlinkDebtPaymentExpenseCommand command);

    ReconciliationDuplicateCheckResponse duplicateCheck(Long accountId, Long debtId, LocalDate paymentDate, BigDecimal amount);
}
