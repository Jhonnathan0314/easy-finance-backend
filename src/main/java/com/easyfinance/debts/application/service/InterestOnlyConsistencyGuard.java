package com.easyfinance.debts.application.service;

import com.easyfinance.debts.application.port.out.DebtInterestOnlyFactsPort;
import com.easyfinance.debts.application.response.DebtInterestOnlyFacts;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * EF-05 invariants of an INTEREST_ONLY debt, checked under the debt row lock BEFORE any write:
 * total disbursed (sum of ACTIVE capital movements) = total_amount, and
 * remaining_amount = total_amount - capital amortized (sum of capital of ACTIVE payments).
 * A violation rejects the operation without writing (422 DEBT_CAPITAL_INCONSISTENT). STANDARD debts are never checked.
 */
@Component
public class InterestOnlyConsistencyGuard {

    private final DebtInterestOnlyFactsPort factsPort;

    public InterestOnlyConsistencyGuard(DebtInterestOnlyFactsPort factsPort) {
        this.factsPort = factsPort;
    }

    public void requireConsistent(Debt debt) {
        if (factsPort == null || !debt.isInterestOnly()) {
            return;
        }
        DebtInterestOnlyFacts facts = factsPort.findByDebtIds(debt.accountId(), List.of(debt.id())).get(debt.id());
        BigDecimal disbursed = facts == null ? BigDecimal.ZERO : facts.initialPrincipal().add(facts.additionalDisbursementsTotal());
        BigDecimal amortized = facts == null ? BigDecimal.ZERO : facts.capitalAmortized();
        boolean disbursedOk = disbursed.compareTo(debt.totalAmount().amount()) == 0;
        boolean pendingOk = debt.totalAmount().amount().subtract(amortized).compareTo(debt.remainingBalance().amount()) == 0;
        if (!disbursedOk || !pendingOk) {
            throw new BusinessRuleViolationException(
                    "DEBT_CAPITAL_INCONSISTENT",
                    "The debt capital is inconsistent (capital movements, total or remaining balance do not reconcile); the operation was rejected without changes."
            );
        }
    }
}
