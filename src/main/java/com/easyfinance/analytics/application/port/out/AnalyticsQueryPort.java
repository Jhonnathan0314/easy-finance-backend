package com.easyfinance.analytics.application.port.out;

import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.ExpenseSummaryQuery;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsQuery;
import com.easyfinance.analytics.application.response.BudgetSummaryResponse;
import com.easyfinance.analytics.application.response.BudgetVsExpensesCategoryItem;
import com.easyfinance.analytics.application.response.CashflowItem;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.CategoryAmountItem;
import com.easyfinance.analytics.application.response.DebtSummaryResponse;
import com.easyfinance.analytics.application.response.DebtAnalyticsResponse;
import com.easyfinance.analytics.application.response.ExpenseSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.analytics.application.response.PaymentMethodAmountItem;
import com.easyfinance.analytics.application.response.PaymentMethodTypeAmountItem;

import com.easyfinance.analytics.application.response.BudgetPeriodSnapshot;
import com.easyfinance.periods.domain.ResolvedPeriod;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface AnalyticsQueryPort {
    MonthlySummaryResponse getMonthlySummary(Long accountId, Integer year, Integer month, LocalDate startInclusive, LocalDate endInclusive);

    CashflowSummaryResponse getCashflowSummary(CashflowSummaryQuery query);

    ExpenseSummaryResponse getExpenseSummary(ExpenseSummaryQuery query);

    List<CashflowItem> getCashflow(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, Long participantId);

    /** groupBy=CYCLE: groups by the label of the given consecutive periods, which must cover [from, to]. Items come without range. */
    List<CashflowItem> getCashflowByCycles(Long accountId, LocalDate from, LocalDate to, Long participantId, List<ResolvedPeriod> periods);

    List<CategoryAmountItem> getExpensesByCategory(ExpenseBreakdownQuery query);

    List<CategoryAmountItem> getIncomesByCategory(IncomeBreakdownQuery query);

    /** CICLOS-01 F4: financial periods that have at least one explicitly assigned income (any status). */
    List<java.time.YearMonth> assignedIncomeLabels(Long accountId);

    /**
     * Incomes by category on the ASSIGNED basis: an income counts at its effective date, which is the received date when it is automatic
     * and the start of its assigned period's window ({@code labelStarts}) when it is explicit. Each income counts exactly once.
     */
    List<CategoryAmountItem> getAssignedIncomesByCategory(IncomeBreakdownQuery query, java.util.Map<java.time.YearMonth, LocalDate> labelStarts);

    /** The same incomes (same filters) by received date and by effective date. {@code status == null} means ACTIVE. */
    com.easyfinance.analytics.application.response.IncomeBridge getIncomeBridge(
            Long accountId, LocalDate from, LocalDate to, Long categoryId, Long participantId,
            com.easyfinance.income.domain.model.IncomeStatus status, java.util.Map<java.time.YearMonth, LocalDate> labelStarts);

    List<PaymentMethodAmountItem> getExpensesByPaymentMethod(ExpenseBreakdownQuery query);

    List<PaymentMethodTypeAmountItem> getExpensesByPaymentMethodType(ExpenseBreakdownQuery query);

    DebtSummaryResponse getDebtSummary(Long accountId);
    DebtAnalyticsResponse getDebtAnalytics(DebtAnalyticsQuery query);

    BudgetSummaryResponse getBudgetSummary(Long accountId, Integer year, Integer month);

    Optional<BudgetPeriodSnapshot> findBudgetPeriod(Long accountId, Integer year, Integer month);

    List<BudgetVsExpensesCategoryItem> getBudgetVsExpensesByCategory(Long accountId, Integer year, Integer month, LocalDate from, LocalDate to);
}
