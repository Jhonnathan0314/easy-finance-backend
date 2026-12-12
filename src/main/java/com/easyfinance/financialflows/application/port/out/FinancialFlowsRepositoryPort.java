package com.easyfinance.financialflows.application.port.out;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Read side of EF-09 over v_financial_events and the principal-change views. Every method is account-scoped. */
public interface FinancialFlowsRepositoryPort {

    /**
     * Events grouped by day and component. capture: C = placed in the balance of an ACTIVE financial account (dated after its opening), U = unassigned (no financial account)
     * after the cutoff, V = not covered by any balance (before an opening, account without opening, or no opening at all).
     */
    record EventAgg(LocalDate date, String sourceType, String component, String economicClass, String cashSection, boolean monetary, String capture, BigDecimal amount,
                    BigDecimal consumption, BigDecimal financingCost, BigDecimal liquidity, BigDecimal card, BigDecimal debt, BigDecimal receivable, BigDecimal netWorth) {
    }

    List<EventAgg> eventAggregates(long accountId, LocalDate from, LocalDate to, LocalDate cutoff, Long participantId);

    record PrincipalBalances(BigDecimal receivables, BigDecimal debts) {
    }

    /** Principal of receivables and debts (not cancelled) AT {@code asOf}: current balance reversed by the exact-dated changes after asOf. */
    PrincipalBalances principalAt(long accountId, LocalDate asOf);

    record EventRow(String eventId, LocalDate date, String sourceType, long sourceId, String component, String economicClass, String cashSection, boolean monetary, BigDecimal amount,
                    BigDecimal consumption, BigDecimal financingCost, BigDecimal liquidity, BigDecimal card, BigDecimal debt, BigDecimal receivable, BigDecimal netWorth,
                    Long financialAccountId, Long paymentMethodId, Long participantId, String domain, String flags) {
    }

    List<EventRow> events(long accountId, LocalDate from, LocalDate to, String economicClass, int page, int size);

    long countEvents(long accountId, LocalDate from, LocalDate to, String economicClass);

    /** Rows per economic class for the filter of the page (counts of the whole filtered set). */
    java.util.Map<String, Long> countsByClass(long accountId, LocalDate from, LocalDate to);

    /** Informative only: movements of loans and receivables registered WITHOUT cash effect (historical). Never degrades completeness by themselves. */
    record MovementsWithoutCash(long debtMovements, BigDecimal debtAmount, long debtMovementsUndated, long receivableMovements) {
    }

    MovementsWithoutCash movementsWithoutCash(long accountId);
}
