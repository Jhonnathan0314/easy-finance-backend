package com.easyfinance.analytics.entrypoint.rest.mapper;

import com.easyfinance.analytics.application.response.BudgetSummaryResponse;
import com.easyfinance.analytics.application.response.ReconciliationSummary;
import com.easyfinance.analytics.entrypoint.rest.dto.ReconciliationSummaryDto;
import com.easyfinance.analytics.application.response.BudgetVsExpensesByCategoryResponse;
import com.easyfinance.analytics.application.response.BudgetVsExpensesCategoryItem;
import com.easyfinance.analytics.application.response.CashflowItem;
import com.easyfinance.analytics.application.response.CashflowResponse;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.CategoryAmountItem;
import com.easyfinance.analytics.application.response.CategoryBreakdownResponse;
import com.easyfinance.analytics.application.response.IncomeBridge;
import com.easyfinance.analytics.entrypoint.rest.dto.IncomeBridgeDto;
import com.easyfinance.analytics.application.response.DebtSummaryResponse;
import com.easyfinance.analytics.application.response.DebtAnalyticsResponse;
import com.easyfinance.analytics.application.response.ExpenseSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.analytics.application.response.PaymentMethodAmountItem;
import com.easyfinance.analytics.application.response.PaymentMethodBreakdownResponse;
import com.easyfinance.analytics.application.response.PaymentMethodTypeAmountItem;
import com.easyfinance.analytics.application.response.PaymentMethodTypeBreakdownResponse;
import com.easyfinance.analytics.entrypoint.rest.dto.BudgetSummaryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.BudgetVsExpensesByCategoryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.BudgetVsExpensesCategoryItemDto;
import com.easyfinance.analytics.entrypoint.rest.dto.CashflowItemDto;
import com.easyfinance.analytics.entrypoint.rest.dto.CashflowResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.CashflowSummaryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.CategoryAmountItemDto;
import com.easyfinance.analytics.entrypoint.rest.dto.CategoryBreakdownResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.DebtSummaryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.DebtAnalyticsResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.ExpenseSummaryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.MonthlySummaryResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.PaymentMethodAmountItemDto;
import com.easyfinance.analytics.entrypoint.rest.dto.PaymentMethodBreakdownResponseDto;
import com.easyfinance.analytics.entrypoint.rest.dto.PaymentMethodTypeAmountItemDto;
import com.easyfinance.analytics.entrypoint.rest.dto.PaymentMethodTypeBreakdownResponseDto;

public final class AnalyticsRestMapper {

    private AnalyticsRestMapper() {
    }

    public static MonthlySummaryResponseDto toDto(MonthlySummaryResponse response) {
        return new MonthlySummaryResponseDto(
                response.accountId(),
                response.year(),
                response.month(),
                response.totalIncome(),
                response.totalExpenses(),
                response.netBalance(),
                response.netCashBalance(),
                response.totalDebtRemaining(),
                response.totalDebtPaidInMonth(),
                response.activeDebtsCount(),
                response.paidDebtsCount(),
                response.budgetExpected(),
                response.budgetPaid(),
                response.budgetPending(),
                toDto(response.reconciliation()),
                response.generatedAt(),
                response.periodType(),
                response.periodStart(),
                response.periodEnd(),
                response.cycleStartDay(),
                response.receivedIncome(),
                response.assignedIncome(),
                response.incomeBasis(),
                toDto(response.incomeBridge())
        );
    }

    public static CategoryBreakdownResponseDto toDto(CategoryBreakdownResponse response) {
        return new CategoryBreakdownResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.items().stream().map(AnalyticsRestMapper::toDto).toList(),
                response.incomeBasis(),
                toDto(response.incomeBridge())
        );
    }

    public static IncomeBridgeDto toDto(IncomeBridge bridge) {
        return bridge == null ? null : new IncomeBridgeDto(bridge.received(), bridge.assigned(), bridge.difference());
    }

    public static DebtSummaryResponseDto toDto(DebtSummaryResponse response) {
        return new DebtSummaryResponseDto(
                response.accountId(),
                response.activeDebtsCount(),
                response.paidDebtsCount(),
                response.cancelledDebtsCount(),
                response.totalDebtAmount(),
                response.totalRemainingBalance(),
                response.totalPaidAmount(),
                response.manualDebtsCount(),
                response.installmentExpenseDebtsCount()
        );
    }

    public static DebtAnalyticsResponseDto toDto(DebtAnalyticsResponse response) {
        var s = response.summary();
        return new DebtAnalyticsResponseDto(response.accountId(), response.from().toString(), response.to().toString(), response.groupBy().name(),
                response.state().name(), new DebtAnalyticsResponseDto.Summary(s.originalAmount(), s.remainingAmount(), s.capitalPaid(), s.interestPaid(), s.totalPaid(),
                s.activeDebtsCount(), s.paidDebtsCount(), s.cancelledDebtsCount(), s.debtsCount()),
                response.periods().stream().map(p -> new DebtAnalyticsResponseDto.Period(p.period(), p.capitalPaid(), p.interestPaid(), p.totalPaid())).toList(),
                response.debts().stream().map(d -> new DebtAnalyticsResponseDto.Debt(d.debtId(), d.name(), d.state(), d.originalAmount(), d.capitalPaid(), d.interestPaid(), d.totalPaid(), d.remainingAmount(), d.paidPercentage(), d.paymentsCount())).toList(),
                response.generatedAt());
    }

    public static BudgetSummaryResponseDto toDto(BudgetSummaryResponse response) {
        return new BudgetSummaryResponseDto(
                response.accountId(),
                response.year(),
                response.month(),
                response.budgetId(),
                response.expectedAmount(),
                response.paidAmount(),
                response.pendingAmount(),
                response.impactsCount(),
                response.paidImpactsCount(),
                response.activeImpactsCount(),
                response.subBudgetsCount(),
                response.periodType(),
                response.periodStart(),
                response.periodEnd()
        );
    }

    public static BudgetVsExpensesByCategoryResponseDto toDto(BudgetVsExpensesByCategoryResponse response) {
        return new BudgetVsExpensesByCategoryResponseDto(
                response.accountId(),
                response.year(),
                response.month(),
                response.from(),
                response.to(),
                response.items().stream().map(AnalyticsRestMapper::toDto).toList(),
                response.periodType(),
                response.periodStart(),
                response.periodEnd()
        );
    }

    public static CashflowSummaryResponseDto toDto(CashflowSummaryResponse response) {
        return new CashflowSummaryResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.totalIncome(),
                response.totalSimpleExpenseOutflow(),
                response.totalDebtPaymentOutflow(),
                response.totalOutflow(),
                response.netCashflow(),
                response.totalDebtPaymentAlreadyWithheld(),
                toDto(response.reconciliation()),
                response.generatedAt(),
                response.incomeBasis(),
                response.receivedIncome(),
                response.assignedIncome(),
                response.netReceivedCashflow(),
                toDto(response.incomeBridge())
        );
    }

    public static ExpenseSummaryResponseDto toDto(ExpenseSummaryResponse response) {
        return new ExpenseSummaryResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.totalSimpleExpenses(),
                response.totalInstallmentPurchases(),
                response.totalExpensesConceptual(),
                response.expensesCount(),
                response.generatedAt()
        );
    }

    public static CashflowResponseDto toDto(CashflowResponse response) {
        return new CashflowResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.groupBy().name(),
                response.items().stream().map(AnalyticsRestMapper::toDto).toList(),
                response.periodType(),
                response.incomeBasis()
        );
    }

    public static PaymentMethodBreakdownResponseDto toDto(PaymentMethodBreakdownResponse response) {
        return new PaymentMethodBreakdownResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.items().stream().map(AnalyticsRestMapper::toDto).toList()
        );
    }

    public static PaymentMethodTypeBreakdownResponseDto toDto(PaymentMethodTypeBreakdownResponse response) {
        return new PaymentMethodTypeBreakdownResponseDto(
                response.accountId(),
                response.from(),
                response.to(),
                response.items().stream().map(AnalyticsRestMapper::toDto).toList()
        );
    }

    private static CategoryAmountItemDto toDto(CategoryAmountItem item) {
        return new CategoryAmountItemDto(item.categoryId(), item.categoryName(), item.amount(), item.count(), item.aggregationLevel());
    }

    private static CashflowItemDto toDto(CashflowItem item) {
        return new CashflowItemDto(
                item.period(),
                item.totalIncome(),
                item.simpleExpenseOutflow(),
                item.debtPaymentOutflow(),
                item.totalOutflow(),
                item.netCashflow(),
                item.periodStart(),
                item.periodEnd()
        );
    }

    private static PaymentMethodAmountItemDto toDto(PaymentMethodAmountItem item) {
        return new PaymentMethodAmountItemDto(item.paymentMethodId(), item.paymentMethodName(), item.amount(), item.count());
    }

    private static PaymentMethodTypeAmountItemDto toDto(PaymentMethodTypeAmountItem item) {
        return new PaymentMethodTypeAmountItemDto(item.paymentMethodType(), item.amount(), item.count());
    }

    private static BudgetVsExpensesCategoryItemDto toDto(BudgetVsExpensesCategoryItem item) {
        return new BudgetVsExpensesCategoryItemDto(
                item.categoryId(),
                item.categoryName(),
                item.budgetedAmount(),
                item.spentAmount(),
                item.remainingAmount(),
                item.executionPercentage()
        );
    }

    public static ReconciliationSummaryDto toDto(ReconciliationSummary summary) {
        ReconciliationSummary value = summary == null ? ReconciliationSummary.empty() : summary;
        return new ReconciliationSummaryDto(value.reconciledExpensesAmount(), value.cashDuplicateRemovedAmount(), value.excessPaidAmount(),
                value.recordDifferenceAmount(), value.paymentAboveExpenseAmount());
    }
}
