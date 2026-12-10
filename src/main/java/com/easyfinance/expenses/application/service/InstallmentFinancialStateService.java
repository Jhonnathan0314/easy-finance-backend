package com.easyfinance.expenses.application.service;

import com.easyfinance.expenses.application.port.out.InstallmentDebtFactsPort;
import com.easyfinance.expenses.application.response.InstallmentDebtSummaryResponse;
import com.easyfinance.expenses.domain.model.Expense;
import com.easyfinance.expenses.domain.model.ExpenseStatus;
import com.easyfinance.expenses.domain.model.ExpenseType;
import com.easyfinance.expenses.domain.model.InstallmentDebtFacts;
import com.easyfinance.expenses.domain.model.InstallmentFinancialAssessment;
import com.easyfinance.expenses.domain.model.InstallmentFinancialStateClassifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** EF-04: derives the financial state of installment purchases in batch, always from the current debt data. */
@Service
public class InstallmentFinancialStateService {

    private static final int BATCH_SIZE = 500;

    private final InstallmentDebtFactsPort factsPort;

    public InstallmentFinancialStateService(InstallmentDebtFactsPort factsPort) {
        this.factsPort = factsPort;
    }

    /** Minimal data of an installment purchase needed to derive its state. */
    public record PurchaseRef(Long id, ExpenseStatus status, BigDecimal amount) {
    }

    /** Assessments by expense id; only INSTALLMENT expenses are present (SIMPLE ones have no financial state). */
    public Map<Long, InstallmentFinancialAssessment> assess(Long accountId, Collection<Expense> expenses) {
        return assessPurchases(accountId, expenses.stream()
                .filter(expense -> expense.expenseType() == ExpenseType.INSTALLMENT)
                .map(expense -> new PurchaseRef(expense.id(), expense.status(), expense.amount().amount()))
                .toList());
    }

    /** Same derivation for already-known INSTALLMENT purchases (used by the Excel export). */
    public Map<Long, InstallmentFinancialAssessment> assessPurchases(Long accountId, Collection<PurchaseRef> installments) {
        Map<Long, InstallmentFinancialAssessment> result = new HashMap<>();
        if (installments.isEmpty()) {
            return result;
        }
        Map<Long, InstallmentDebtFacts> facts = new HashMap<>();
        List<Long> ids = new ArrayList<>(installments.stream().map(PurchaseRef::id).toList());
        for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
            facts.putAll(factsPort.findByOriginExpenseIds(accountId, ids.subList(from, Math.min(ids.size(), from + BATCH_SIZE))));
        }
        for (PurchaseRef purchase : installments) {
            result.put(purchase.id(), InstallmentFinancialStateClassifier.classify(purchase.status(), purchase.amount(), facts.get(purchase.id())));
        }
        return result;
    }

    public static InstallmentDebtSummaryResponse toSummary(InstallmentFinancialAssessment assessment) {
        InstallmentDebtFacts debt = assessment.debt();
        if (debt == null) {
            return null;
        }
        return new InstallmentDebtSummaryResponse(
                debt.debtId(),
                debt.debtState().name(),
                debt.originalCapital(),
                debt.amortizedCapital(),
                debt.storedRemaining(),
                debt.interestPaid(),
                assessment.consistent()
        );
    }
}
