package com.easyfinance.debts.entrypoint.rest.mapper;

import com.easyfinance.debts.application.response.DebtPaymentReconciliationResponse;
import com.easyfinance.debts.application.response.ReconciliationAmountsResponse;
import com.easyfinance.debts.application.response.ReconciliationCandidatesResponse;
import com.easyfinance.debts.application.response.ReconciliationDifferencesResponse;
import com.easyfinance.debts.application.response.ReconciliationDuplicateCheckResponse;
import com.easyfinance.debts.application.response.ReconciliationPreviewResponse;
import com.easyfinance.debts.entrypoint.rest.dto.DebtPaymentReconciliationResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationAmountsDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationCandidatesResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationDifferenceTreatmentDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationDifferencesDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationDuplicateCheckResponseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationExpenseDto;
import com.easyfinance.debts.entrypoint.rest.dto.ReconciliationPreviewResponseDto;
import com.easyfinance.expenses.application.response.ExpenseResponse;

import java.util.List;

public final class DebtPaymentReconciliationRestMapper {

    private DebtPaymentReconciliationRestMapper() {
    }

    public static ReconciliationExpenseDto toDto(ExpenseResponse e) {
        return new ReconciliationExpenseDto(
                e.id(), e.accountId(), e.categoryId(), e.paymentMethodId(), e.participantId(), e.description(), e.amount(), e.currency(),
                e.expenseDate(), e.paymentState(), e.status(), e.expenseType(), e.sourceType(), e.sourceDebtPaymentId(), e.sourceDebtId(),
                e.createdAt(), e.updatedAt(), e.reconciledDebtPaymentId(), treatment(e.reconciliationDifferenceTreatment()), e.reconciledAt(), e.reconciledBy());
    }

    public static ReconciliationAmountsDto toDto(ReconciliationAmountsResponse a) {
        return new ReconciliationAmountsDto(a.coveredAmount(), a.cashOutflowAmount(), a.excessCashAmount(), a.recordDifferenceAmount(),
                a.paymentAboveExpenseAmount(), a.cashDuplicateRemovedAmount());
    }

    public static ReconciliationDifferencesDto toDto(ReconciliationDifferencesResponse d) {
        return new ReconciliationDifferencesDto(d.amountDifference(), d.daysDifference(), d.monthDifferent(), d.participantDifferent(), d.paymentMethodDifferent());
    }

    public static ReconciliationCandidatesResponseDto toDto(ReconciliationCandidatesResponse r) {
        return new ReconciliationCandidatesResponseDto(r.paymentBlockingReasons(), r.from(), r.to(), r.candidates().stream()
                .map(c -> new ReconciliationCandidatesResponseDto.CandidateDto(toDto(c.expense()), c.eligible(), c.blockingReasons(), c.amountDifference(),
                        c.daysDifference(), c.monthDifferent(), c.sameParticipant(), c.samePaymentMethod()))
                .toList());
    }

    public static ReconciliationDuplicateCheckResponseDto toDto(ReconciliationDuplicateCheckResponse r) {
        return new ReconciliationDuplicateCheckResponseDto(r.possibleMatches().stream()
                .map(m -> new ReconciliationDuplicateCheckResponseDto.PossibleMatchDto(toDto(m.expense()), m.daysDifference(), m.amountDifference()))
                .toList());
    }

    public static DebtPaymentReconciliationResponseDto toDto(DebtPaymentReconciliationResponse r) {
        return new DebtPaymentReconciliationResponseDto(r.accountId(), r.debtId(), r.paymentId(), r.expenseId(), toDto(r.expense()), r.paymentAmount(),
                r.paymentDate(), treatment(r.differenceTreatment()), r.reconciledAt(), r.reconciledBy(), toDto(r.differences()), toDto(r.amounts()));
    }

    public static ReconciliationPreviewResponseDto toDto(ReconciliationPreviewResponse r) {
        var p = r.payment();
        var i = r.impact();
        var b = i.budget();
        List<ReconciliationDifferenceTreatmentDto> allowed = r.allowedTreatments().stream().map(DebtPaymentReconciliationRestMapper::treatment).toList();
        return new ReconciliationPreviewResponseDto(
                r.accountId(), r.debtId(), r.paymentId(), r.expenseId(),
                new ReconciliationPreviewResponseDto.PaymentSummaryDto(p.amount(), p.capitalAmount(), p.interestAmount(), p.paymentDate(),
                        p.participantId(), p.status(), p.cashflowTreatment(), p.hasGeneratedExpense()),
                toDto(r.expense()), r.eligible(), r.blockingReasons(), toDto(r.differences()), r.requiredAcknowledgements(), allowed,
                r.treatmentRequired(), treatment(r.differenceTreatment()), toDto(r.amounts()),
                new ReconciliationPreviewResponseDto.ImpactDto(
                        i.periods().stream().map(x -> new ReconciliationPreviewResponseDto.PeriodImpactDto(x.period(), x.cashBefore(), x.cashAfter(),
                                x.conceptualBefore(), x.conceptualAfter())).toList(),
                        new ReconciliationPreviewResponseDto.RangeImpactDto(i.range().cashBefore(), i.range().cashAfter(), i.range().conceptualBefore(), i.range().conceptualAfter()),
                        i.paymentCashDate(), i.excessCashDate(), i.expensePeriod(), i.paymentPeriod(),
                        new ReconciliationPreviewResponseDto.BudgetImpactDto(b.changes(), b.executionAmount(), b.categoryId(), b.participantId(), b.period(), b.note())),
                r.previewFingerprint());
    }

    private static ReconciliationDifferenceTreatmentDto treatment(String value) {
        return value == null ? null : ReconciliationDifferenceTreatmentDto.valueOf(value);
    }
}
