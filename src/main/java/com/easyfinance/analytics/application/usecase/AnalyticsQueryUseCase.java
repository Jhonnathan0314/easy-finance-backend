package com.easyfinance.analytics.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.analytics.application.port.in.GetBudgetVsExpensesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetCashflowPort;
import com.easyfinance.analytics.application.port.in.GetCashflowSummaryPort;
import com.easyfinance.analytics.application.port.in.GetBudgetSummaryPort;
import com.easyfinance.analytics.application.port.in.GetDebtSummaryPort;
import com.easyfinance.analytics.application.port.in.GetDebtAnalyticsPort;
import com.easyfinance.analytics.application.port.in.GetExpenseSummaryPort;
import com.easyfinance.analytics.application.port.in.GetExpensesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetExpensesByPaymentMethodPort;
import com.easyfinance.analytics.application.port.in.GetExpensesByPaymentMethodTypePort;
import com.easyfinance.analytics.application.port.in.GetIncomesByCategoryPort;
import com.easyfinance.analytics.application.port.in.GetMonthlySummaryPort;
import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsQuery;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.ExpenseSummaryQuery;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.MonthlyAnalyticsQuery;
import com.easyfinance.analytics.application.response.BudgetSummaryResponse;
import com.easyfinance.analytics.application.response.BudgetVsExpensesByCategoryResponse;
import com.easyfinance.analytics.application.response.CashflowResponse;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.CategoryBreakdownResponse;
import com.easyfinance.analytics.application.response.DebtSummaryResponse;
import com.easyfinance.analytics.application.response.DebtAnalyticsResponse;
import com.easyfinance.analytics.application.response.ExpenseSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.analytics.application.response.PaymentMethodBreakdownResponse;
import com.easyfinance.analytics.application.response.PaymentMethodTypeBreakdownResponse;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.periods.domain.PeriodResolver;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import com.easyfinance.analytics.application.response.BudgetPeriodSnapshot;
import com.easyfinance.analytics.application.response.CashflowItem;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class AnalyticsQueryUseCase implements
        GetMonthlySummaryPort,
        GetCashflowSummaryPort,
        GetExpenseSummaryPort,
        GetCashflowPort,
        GetExpensesByCategoryPort,
        GetExpensesByPaymentMethodPort,
        GetExpensesByPaymentMethodTypePort,
        GetIncomesByCategoryPort,
        GetDebtSummaryPort,
        GetDebtAnalyticsPort,
        GetBudgetSummaryPort,
        GetBudgetVsExpensesByCategoryPort {

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService accountAuthorizationService;
    private final AnalyticsQueryPort analyticsQueryPort;
    private final PeriodResolutionService periodResolution;

    public AnalyticsQueryUseCase(
            CurrentUserProvider currentUserProvider,
            AccountAuthorizationService accountAuthorizationService,
            AnalyticsQueryPort analyticsQueryPort,
            PeriodResolutionService periodResolution
    ) {
        this.currentUserProvider = currentUserProvider;
        this.accountAuthorizationService = accountAuthorizationService;
        this.analyticsQueryPort = analyticsQueryPort;
        this.periodResolution = periodResolution;
    }

    @Override
    @Transactional(readOnly = true)
    public MonthlySummaryResponse getMonthlySummary(MonthlyAnalyticsQuery query) {
        requireActiveMember(query.accountId());
        ResolvedPeriod period = periodResolution.resolve(query.accountId(), query.effectivePeriodType(), query.cycleStartDay(), YearMonth.of(query.year(), query.month()));
        return analyticsQueryPort.getMonthlySummary(query.accountId(), query.year(), query.month(), period.start(), period.end())
                .withPeriod(query.effectivePeriodType().name(), period.start(), period.end(),
                        query.effectivePeriodType() == PeriodType.RETROSPECTIVE_CYCLE ? query.cycleStartDay() : null)
                .withIncomeBasis(query.received());
    }

    @Override
    @Transactional(readOnly = true)
    public CashflowSummaryResponse getCashflowSummary(CashflowSummaryQuery query) {
        requireActiveMember(query.accountId());
        // Expenses and debt payments are by their own date. Income follows the chosen basis: ASSIGNED (default) = financial period, RECEIVED = real cash by received date.
        var bridge = analyticsQueryPort.getIncomeBridge(
                query.accountId(), query.from(), query.to(), query.categoryId(), query.participantId(), null, assignedWindows(query.accountId(), query.from(), query.to()));
        return analyticsQueryPort.getCashflowSummary(query).withIncomeBasis(query.received(), bridge);
    }

    @Override
    @Transactional(readOnly = true)
    public ExpenseSummaryResponse getExpenseSummary(ExpenseSummaryQuery query) {
        requireActiveMember(query.accountId());
        return analyticsQueryPort.getExpenseSummary(query);
    }

    @Override
    @Transactional(readOnly = true)
    public CashflowResponse getCashflow(CashflowQuery query) {
        requireActiveMember(query.accountId());
        if (query.groupBy() == CashflowGroupBy.CYCLE) {
            PeriodType mode = query.periodType() == null ? PeriodType.FINANCIAL_CYCLE : query.periodType();
            PeriodResolver resolver = periodResolution.resolver(query.accountId(), mode, query.cycleStartDay());
            List<ResolvedPeriod> periods = resolver.covering(query.from(), query.to());
            Map<String, ResolvedPeriod> byLabel = periods.stream().collect(Collectors.toMap(p -> p.label().toString(), Function.identity()));
            List<CashflowItem> items = analyticsQueryPort.getCashflowByCycles(query.accountId(), query.from(), query.to(), query.participantId(), periods).stream()
                    .map(item -> item.withRange(byLabel.get(item.period()).start(), byLabel.get(item.period()).end()))
                    .toList();
            boolean received = query.incomeBasis() == com.easyfinance.income.application.query.IncomeBasis.RECEIVED;
            if (!received) {
                items = withAssignedIncome(query, periods, items);
            }
            return new CashflowResponse(query.accountId(), query.from(), query.to(), query.groupBy(), items, mode.name(), received ? "RECEIVED" : "ASSIGNED");
        }
        return new CashflowResponse(
                query.accountId(),
                query.from(),
                query.to(),
                query.groupBy(),
                analyticsQueryPort.getCashflow(query.accountId(), query.from(), query.to(), query.groupBy(), query.participantId()),
                PeriodType.CALENDAR_MONTH.name(),
                "RECEIVED"
        );
    }

    /**
     * groupBy=CYCLE on the ASSIGNED basis: each period's income is the one of its LABEL (explicit assignment or reception month + 1), for the periods whose window start lies in
     * [from,to] (the same membership as every ASSIGNED query); outflows stay by date. Periods with no activity are omitted, as in the received series.
     */
    private List<CashflowItem> withAssignedIncome(CashflowQuery query, List<ResolvedPeriod> periods, List<CashflowItem> received) {
        Map<String, CashflowItem> byLabel = received.stream().collect(Collectors.toMap(CashflowItem::period, Function.identity()));
        List<CashflowItem> out = new java.util.ArrayList<>();
        for (ResolvedPeriod p : periods) {
            CashflowItem base = byLabel.get(p.label().toString());
            java.math.BigDecimal simple = base == null ? java.math.BigDecimal.ZERO : base.simpleExpenseOutflow();
            java.math.BigDecimal debt = base == null ? java.math.BigDecimal.ZERO : base.debtPaymentOutflow();
            boolean member = !p.start().isBefore(query.from()) && !p.start().isAfter(query.to());
            java.math.BigDecimal income = member ? analyticsQueryPort.getAssignedIncomeOfPeriod(query.accountId(), query.participantId(), p) : java.math.BigDecimal.ZERO;
            if (income.signum() == 0 && simple.signum() == 0 && debt.signum() == 0) continue;
            java.math.BigDecimal outflow = simple.add(debt);
            out.add(new CashflowItem(p.label().toString(), income, simple, debt, outflow, income.subtract(outflow), p.start(), p.end()));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public CategoryBreakdownResponse getExpensesByCategory(ExpenseBreakdownQuery query) {
        requireActiveMember(query.accountId());
        return new CategoryBreakdownResponse(
                query.accountId(),
                query.from(),
                query.to(),
                analyticsQueryPort.getExpensesByCategory(query)
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentMethodBreakdownResponse getExpensesByPaymentMethod(ExpenseBreakdownQuery query) {
        requireActiveMember(query.accountId());
        return new PaymentMethodBreakdownResponse(
                query.accountId(),
                query.from(),
                query.to(),
                analyticsQueryPort.getExpensesByPaymentMethod(query)
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentMethodTypeBreakdownResponse getExpensesByPaymentMethodType(ExpenseBreakdownQuery query) {
        requireActiveMember(query.accountId());
        return new PaymentMethodTypeBreakdownResponse(
                query.accountId(),
                query.from(),
                query.to(),
                analyticsQueryPort.getExpensesByPaymentMethodType(query)
        );
    }

    @Override
    @Transactional(readOnly = true)
    public CategoryBreakdownResponse getIncomesByCategory(IncomeBreakdownQuery query) {
        requireActiveMember(query.accountId());
        List<ResolvedPeriod> starts = assignedWindows(query.accountId(), query.from(), query.to());
        boolean assigned = query.incomeBasis() != IncomeBasis.RECEIVED;
        return new CategoryBreakdownResponse(
                query.accountId(),
                query.from(),
                query.to(),
                assigned ? analyticsQueryPort.getAssignedIncomesByCategory(query, starts) : analyticsQueryPort.getIncomesByCategory(query),
                assigned ? "ASSIGNED" : "RECEIVED",
                analyticsQueryPort.getIncomeBridge(query.accountId(), query.from(), query.to(), query.categoryId(), query.participantId(), query.status(), starts)
        );
    }

    /** The account's operative periods whose window START lies in [from,to]: the single membership criterion of the ASSIGNED basis (automatic and explicit alike). */
    private List<ResolvedPeriod> assignedWindows(Long accountId, LocalDate from, LocalDate to) {
        PeriodResolver resolver = periodResolution.operative(accountId);
        return resolver.range(resolver.labelOf(from), resolver.labelOf(to).plusMonths(1)).stream()
                .filter(p -> !p.start().isBefore(from) && !p.start().isAfter(to)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DebtSummaryResponse getDebtSummary(Long accountId) {
        requireActiveMember(accountId);
        return analyticsQueryPort.getDebtSummary(accountId);
    }

    @Override
    @Transactional(readOnly = true)
    public DebtAnalyticsResponse getDebtAnalytics(DebtAnalyticsQuery query) {
        requireActiveMember(query.accountId());
        return analyticsQueryPort.getDebtAnalytics(query);
    }

    @Override
    @Transactional(readOnly = true)
    public BudgetSummaryResponse getBudgetSummary(MonthlyAnalyticsQuery query) {
        requireActiveMember(query.accountId());
        BudgetSummaryResponse summary = analyticsQueryPort.getBudgetSummary(query.accountId(), query.year(), query.month());
        if (summary.periodStart() != null) {
            return summary; // an existing budget always runs on its own snapshot (the adapter filled it in)
        }
        ResolvedPeriod fallback = periodResolution.resolve(query.accountId(), query.effectivePeriodType(), query.cycleStartDay(), YearMonth.of(query.year(), query.month()));
        return summary.withPeriod(query.effectivePeriodType().name(), fallback.start(), fallback.end());
    }

    @Override
    @Transactional(readOnly = true)
    public BudgetVsExpensesByCategoryResponse getBudgetVsExpensesByCategory(MonthlyAnalyticsQuery query) {
        requireActiveMember(query.accountId());
        // an existing budget runs on its own immutable snapshot; periodType/cycleStartDay only decide the range when there is no budget yet
        Optional<BudgetPeriodSnapshot> snapshot = analyticsQueryPort.findBudgetPeriod(query.accountId(), query.year(), query.month());
        String periodType;
        java.time.LocalDate from;
        java.time.LocalDate to;
        if (snapshot.isPresent()) {
            periodType = snapshot.get().periodType();
            from = snapshot.get().start();
            to = snapshot.get().end();
        } else {
            ResolvedPeriod period = periodResolution.resolve(query.accountId(), query.effectivePeriodType(), query.cycleStartDay(), YearMonth.of(query.year(), query.month()));
            periodType = query.effectivePeriodType().name();
            from = period.start();
            to = period.end();
        }
        return new BudgetVsExpensesByCategoryResponse(
                query.accountId(),
                query.year(),
                query.month(),
                from,
                to,
                analyticsQueryPort.getBudgetVsExpensesByCategory(query.accountId(), query.year(), query.month(), from, to),
                periodType,
                from,
                to
        );
    }

    private void requireActiveMember(Long accountId) {
        CurrentUser currentUser = currentUserProvider.currentUser()
                .filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
        accountAuthorizationService.requireActiveMember(accountId, currentUser.participantId());
    }
}
