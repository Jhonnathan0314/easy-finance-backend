package com.easyfinance.analytics.application.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record MonthlySummaryResponse(
        Long accountId,
        Integer year,
        Integer month,
        BigDecimal totalIncome,
        BigDecimal totalExpenses,
        BigDecimal netBalance,
        BigDecimal netCashBalance,
        BigDecimal totalDebtRemaining,
        BigDecimal totalDebtPaidInMonth,
        Long activeDebtsCount,
        Long paidDebtsCount,
        BigDecimal budgetExpected,
        BigDecimal budgetPaid,
        BigDecimal budgetPending,
        ReconciliationSummary reconciliation,
        Instant generatedAt,
        String periodType,
        LocalDate periodStart,
        LocalDate periodEnd,
        Integer cycleStartDay,
        BigDecimal receivedIncome,
        BigDecimal assignedIncome,
        String incomeBasis
) {
    public MonthlySummaryResponse(
            Long accountId, Integer year, Integer month, BigDecimal totalIncome, BigDecimal totalExpenses, BigDecimal netBalance,
            BigDecimal netCashBalance, BigDecimal totalDebtRemaining, BigDecimal totalDebtPaidInMonth, Long activeDebtsCount,
            Long paidDebtsCount, BigDecimal budgetExpected, BigDecimal budgetPaid, BigDecimal budgetPending, ReconciliationSummary reconciliation,
            Instant generatedAt
    ) {
        this(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining, totalDebtPaidInMonth,
                activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, reconciliation, generatedAt, null, null, null, null, totalIncome, totalIncome, "ASSIGNED");
    }

    public MonthlySummaryResponse(
            Long accountId, Integer year, Integer month, BigDecimal totalIncome, BigDecimal totalExpenses, BigDecimal netBalance,
            BigDecimal netCashBalance, BigDecimal totalDebtRemaining, BigDecimal totalDebtPaidInMonth, Long activeDebtsCount,
            Long paidDebtsCount, BigDecimal budgetExpected, BigDecimal budgetPaid, BigDecimal budgetPending, Instant generatedAt
    ) {
        this(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining, totalDebtPaidInMonth,
                activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, ReconciliationSummary.empty(), generatedAt);
    }

    /** CICLOS-01 F4: the two income figures of the same period, with their difference. */
    public IncomeBridge incomeBridge() {
        return IncomeBridge.of(receivedIncome, assignedIncome);
    }

    public MonthlySummaryResponse withPeriod(String periodType, LocalDate periodStart, LocalDate periodEnd, Integer cycleStartDay) {
        return new MonthlySummaryResponse(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining,
                totalDebtPaidInMonth, activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, reconciliation, generatedAt,
                periodType, periodStart, periodEnd, cycleStartDay, receivedIncome, assignedIncome, incomeBasis);
    }

    /** Carries both income figures computed by the query (totalIncome/netBalance keep the ASSIGNED basis here; the use case may switch to RECEIVED). */
    public MonthlySummaryResponse withIncomeBasis(boolean received, BigDecimal receivedIncome, BigDecimal assignedIncome) {
        return new MonthlySummaryResponse(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining,
                totalDebtPaidInMonth, activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, reconciliation, generatedAt,
                periodType, periodStart, periodEnd, cycleStartDay, receivedIncome, assignedIncome, received ? "RECEIVED" : "ASSIGNED");
    }

    public MonthlySummaryResponse withReconciliation(ReconciliationSummary newReconciliation) {
        return new MonthlySummaryResponse(accountId, year, month, totalIncome, totalExpenses, netBalance, netCashBalance, totalDebtRemaining,
                totalDebtPaidInMonth, activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, newReconciliation, generatedAt,
                periodType, periodStart, periodEnd, cycleStartDay, receivedIncome, assignedIncome, incomeBasis);
    }

    /** CICLOS-01 F1: ASSIGNED (default) reports income by financial period; RECEIVED by received date. {@code netCashBalance} always uses received income. */
    public MonthlySummaryResponse withIncomeBasis(boolean received) {
        BigDecimal income = received ? receivedIncome : assignedIncome;
        return new MonthlySummaryResponse(accountId, year, month, income, totalExpenses, income.subtract(totalExpenses), netCashBalance, totalDebtRemaining,
                totalDebtPaidInMonth, activeDebtsCount, paidDebtsCount, budgetExpected, budgetPaid, budgetPending, reconciliation, generatedAt,
                periodType, periodStart, periodEnd, cycleStartDay, receivedIncome, assignedIncome, received ? "RECEIVED" : "ASSIGNED");
    }
}
