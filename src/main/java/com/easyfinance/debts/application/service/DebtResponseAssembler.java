package com.easyfinance.debts.application.service;

import com.easyfinance.debts.application.port.out.DebtInterestOnlyFactsPort;
import com.easyfinance.debts.application.response.DebtCapitalResponse;
import com.easyfinance.debts.application.response.DebtInterestOnlyFacts;
import com.easyfinance.debts.application.response.DebtInterestResponse;
import com.easyfinance.debts.application.response.DebtResponse;
import com.easyfinance.debts.domain.model.Debt;
import com.easyfinance.debts.domain.model.DebtInterestCalculator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Builds {@link DebtResponse}. Scheduled debts are mapped exactly as before; the interest and capital blocks of
 * INTEREST_ONLY debts come from a single grouped query per batch.
 */
@Component
public class DebtResponseAssembler {

    private final DebtInterestOnlyFactsPort factsPort;

    public DebtResponseAssembler(DebtInterestOnlyFactsPort factsPort) {
        this.factsPort = factsPort;
    }

    public DebtResponse toResponse(Debt debt) {
        return toResponses(List.of(debt)).getFirst();
    }

    public List<DebtResponse> toResponses(List<Debt> debts) {
        if (debts.isEmpty()) {
            return List.of();
        }
        List<Debt> interestOnly = debts.stream().filter(Debt::isInterestOnly).toList();
        Map<Long, DebtInterestOnlyFacts> facts = interestOnly.isEmpty()
                ? java.util.Collections.emptyMap()
                : factsPort.findByDebtIds(interestOnly.getFirst().accountId(), interestOnly.stream().map(Debt::id).toList());
        return debts.stream().map(debt -> build(debt, facts.get(debt.id()))).toList();
    }

    private static DebtResponse build(Debt debt, DebtInterestOnlyFacts facts) {
        DebtInterestResponse interest = null;
        DebtCapitalResponse capital = null;
        if (debt.isInterestOnly()) {
            DebtInterestOnlyFacts f = facts == null
                    ? new DebtInterestOnlyFacts(BigDecimal.ZERO, 0, null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)
                    : facts;
            BigDecimal rate = debt.periodicInterestRate();
            interest = new DebtInterestResponse(
                    debt.expectedInterest(),
                    DebtInterestCalculator.nominalAnnualRate(rate),
                    DebtInterestCalculator.effectiveAnnualRate(rate),
                    money(f.interestPaidTotal()),
                    f.interestPaymentsCount(),
                    f.lastInterestPaymentDate()
            );
            BigDecimal totalDisbursed = f.initialPrincipal().add(f.additionalDisbursementsTotal());
            BigDecimal pending = debt.totalAmount().amount().subtract(f.capitalAmortized());
            boolean consistent = totalDisbursed.compareTo(debt.totalAmount().amount()) == 0
                    && pending.compareTo(debt.remainingBalance().amount()) == 0;
            capital = new DebtCapitalResponse(
                    money(f.initialPrincipal()),
                    money(f.additionalDisbursementsTotal()),
                    money(totalDisbursed),
                    money(f.capitalAmortized()),
                    money(pending),
                    consistent
            );
        }
        return new DebtResponse(
                debt.id(),
                debt.accountId(),
                debt.participantId(),
                debt.originExpenseId(),
                debt.sourceType().name(),
                debt.name(),
                debt.description(),
                debt.totalAmount().amount(),
                debt.scheduledTotalAmount().amount(),
                debt.totalAmount().currency().name(),
                debt.remainingBalance().amount(),
                debt.remainingBalance().currency().name(),
                debt.installmentCount(),
                debt.installmentAmount() == null ? null : debt.installmentAmount().amount(),
                debt.installmentAmount() == null ? null : debt.installmentAmount().currency().name(),
                debt.startDate(),
                debt.endDate(),
                debt.state().name(),
                debt.notes(),
                debt.createdAt(),
                debt.updatedAt(),
                debt.repaymentMode().name(),
                debt.periodicInterestRate(),
                debt.interestPeriod() == null ? null : debt.interestPeriod().name(),
                debt.originatedOn(),
                debt.includeInBudget(),
                debt.budgetCategoryId(),
                interest,
                capital
        );
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, java.math.RoundingMode.HALF_UP);
    }
}
