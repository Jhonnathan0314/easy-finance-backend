package com.easyfinance.analytics.infrastructure.persistence.jpa;

import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.CashflowSummaryQuery;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.ExpenseSummaryQuery;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsState;
import com.easyfinance.analytics.application.response.BudgetSummaryResponse;
import com.easyfinance.analytics.application.response.BudgetVsExpensesCategoryItem;
import com.easyfinance.analytics.application.response.CashflowItem;
import com.easyfinance.analytics.application.response.CashflowSummaryResponse;
import com.easyfinance.analytics.application.response.CategoryAmountItem;
import com.easyfinance.analytics.application.response.DebtSummaryResponse;
import com.easyfinance.analytics.application.response.IncomeBridge;
import com.easyfinance.analytics.application.response.DebtAnalyticsResponse;
import com.easyfinance.analytics.application.response.DebtAnalyticsSummary;
import com.easyfinance.analytics.application.response.DebtAnalyticsPeriod;
import com.easyfinance.analytics.application.response.DebtAnalyticsDebt;
import com.easyfinance.analytics.application.response.ExpenseSummaryResponse;
import com.easyfinance.analytics.application.response.MonthlySummaryResponse;
import com.easyfinance.analytics.application.response.PaymentMethodAmountItem;
import com.easyfinance.analytics.application.response.ReconciliationSummary;
import com.easyfinance.analytics.application.response.PaymentMethodTypeAmountItem;
import com.easyfinance.analytics.application.response.BudgetPeriodSnapshot;
import com.easyfinance.periods.domain.ResolvedPeriod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

@Repository
public class JpaAnalyticsQueryAdapter implements AnalyticsQueryPort {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public JpaAnalyticsQueryAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    @Override
    public MonthlySummaryResponse getMonthlySummary(Long accountId, Integer year, Integer month, LocalDate startInclusive, LocalDate endInclusive) {
        MonthlySummaryResponse base = queryMonthlySummary(accountId, year, month, startInclusive, endInclusive);
        ReconciliationSummary reconciliation = reconciliationSummary(accountId, startInclusive, endInclusive, null, null, null);
        return base.withReconciliation(reconciliation);
    }

    private MonthlySummaryResponse queryMonthlySummary(Long accountId, Integer year, Integer month, LocalDate startInclusive, LocalDate endInclusive) {
        // assigned income: explicit label (year, month) or automatic = received in the calendar month before the label (IncomePeriodRule); cash figures keep the window by date
        YearMonth receptionMonth = com.easyfinance.income.domain.model.IncomePeriodRule.receptionMonthOf(YearMonth.of(year, month));
        return jdbcTemplate.queryForObject(
                """
                SELECT
                    COALESCE((SELECT SUM(i.amount) FROM incomes i WHERE i.account_id = ? AND i.status = 'ACTIVE' AND i.income_date BETWEEN ? AND ?), 0) AS total_income,
                    COALESCE((SELECT SUM(e.amount) FROM expenses e WHERE e.account_id = ? AND e.status = 'ACTIVE' AND e.expense_date BETWEEN ? AND ? AND NOT EXISTS (SELECT 1 FROM expenses rx WHERE rx.account_id = e.account_id AND rx.reconciled_debt_payment_id = e.source_debt_payment_id AND rx.status = 'ACTIVE')), 0) AS total_expenses,
                    COALESCE((SELECT SUM(d.remaining_amount) FROM debts d WHERE d.account_id = ? AND d.state = 'ACTIVE'), 0) AS total_debt_remaining,
                    COALESCE((
                        SELECT SUM(dp.amount)
                        FROM debt_payments dp
                        JOIN debts debt ON debt.account_id = dp.account_id AND debt.id = dp.debt_id
                        WHERE dp.account_id = ?
                          AND dp.status = 'ACTIVE'
                          AND dp.payment_date BETWEEN ? AND ?
                          AND debt.state <> 'CANCELLED'
                    ), 0) AS total_debt_paid_in_month,
                    COALESCE((SELECT COUNT(*) FROM debts d WHERE d.account_id = ? AND d.state = 'ACTIVE'), 0) AS active_debts_count,
                    COALESCE((SELECT COUNT(*) FROM debts d WHERE d.account_id = ? AND d.state = 'PAID'), 0) AS paid_debts_count,
                    COALESCE((SELECT SUM(bi.expected_amount) FROM budget_impacts bi JOIN budgets b ON b.account_id=bi.account_id AND b.id=bi.budget_id JOIN debts bd ON bd.account_id=bi.account_id AND bd.id=bi.debt_id WHERE bi.account_id = ? AND bi.period_year = ? AND bi.period_month = ? AND bi.status IN ('ACTIVE', 'PAID') AND (bd.state <> 'PAID' OR COALESCE((SELECT MIN(dp.payment_date) FROM debt_payments dp WHERE dp.account_id=bd.account_id AND dp.debt_id=bd.id AND dp.status='ACTIVE' AND (SELECT COALESCE(SUM(dp2.capital_amount),0) FROM debt_payments dp2 WHERE dp2.account_id=bd.account_id AND dp2.debt_id=bd.id AND dp2.status='ACTIVE' AND (dp2.payment_date < dp.payment_date OR (dp2.payment_date=dp.payment_date AND dp2.id<=dp.id))) >= bd.total_amount), DATE '9999-12-31') >= b.period_start)), 0) AS budget_expected,
                    COALESCE((SELECT SUM(bi.paid_amount) FROM budget_impacts bi JOIN budgets b ON b.account_id=bi.account_id AND b.id=bi.budget_id JOIN debts bd ON bd.account_id=bi.account_id AND bd.id=bi.debt_id WHERE bi.account_id = ? AND bi.period_year = ? AND bi.period_month = ? AND bi.status IN ('ACTIVE', 'PAID') AND (bd.state <> 'PAID' OR COALESCE((SELECT MIN(dp.payment_date) FROM debt_payments dp WHERE dp.account_id=bd.account_id AND dp.debt_id=bd.id AND dp.status='ACTIVE' AND (SELECT COALESCE(SUM(dp2.capital_amount),0) FROM debt_payments dp2 WHERE dp2.account_id=bd.account_id AND dp2.debt_id=bd.id AND dp2.status='ACTIVE' AND (dp2.payment_date < dp.payment_date OR (dp2.payment_date=dp.payment_date AND dp2.id<=dp.id))) >= bd.total_amount), DATE '9999-12-31') >= b.period_start)), 0) AS budget_paid,
                    COALESCE((SELECT SUM(CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount ELSE 0 END) FROM expenses e LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id WHERE e.account_id = ? AND e.expense_date BETWEEN ? AND ? AND e.status = 'ACTIVE' AND e.expense_type = 'SIMPLE' AND e.payment_state = 'PAID' AND e.source_type <> 'DEBT_PAYMENT'), 0) AS cash_simple_expense_outflow,
                    COALESCE((
                        SELECT SUM(dp.amount)
                        FROM debt_payments dp
                        JOIN debts cash_debt ON cash_debt.account_id = dp.account_id AND cash_debt.id = dp.debt_id
                        WHERE dp.account_id = ?
                          AND dp.status = 'ACTIVE'
                          AND dp.payment_date BETWEEN ? AND ?
                          AND dp.cashflow_treatment = 'CASH_OUTFLOW'
                          AND cash_debt.state <> 'CANCELLED'
                    ), 0) AS cash_debt_payment_outflow,
                    COALESCE((SELECT SUM(i.amount) FROM incomes i WHERE i.account_id = ? AND i.status = 'ACTIVE' AND ((i.assigned_period_year = ? AND i.assigned_period_month = ?) OR (i.assigned_period_year IS NULL AND i.income_date BETWEEN ? AND ?))), 0) AS assigned_income
                """,
                (rs, rowNum) -> {
                    BigDecimal receivedIncome = money(rs, "total_income");
                    BigDecimal totalIncome = money(rs, "assigned_income");
                    BigDecimal totalExpenses = money(rs, "total_expenses");
                    BigDecimal budgetExpected = money(rs, "budget_expected");
                    BigDecimal budgetPaid = money(rs, "budget_paid");
                    BigDecimal netCashBalance = receivedIncome
                            .subtract(money(rs, "cash_simple_expense_outflow"))
                            .subtract(money(rs, "cash_debt_payment_outflow"));
                    return new MonthlySummaryResponse(
                            accountId,
                            year,
                            month,
                            totalIncome,
                            totalExpenses,
                            totalIncome.subtract(totalExpenses),
                            netCashBalance,
                            money(rs, "total_debt_remaining"),
                            money(rs, "total_debt_paid_in_month"),
                            count(rs, "active_debts_count"),
                            count(rs, "paid_debts_count"),
                            budgetExpected,
                            budgetPaid,
                            budgetExpected.subtract(budgetPaid),
                            Instant.now()
                    ).withIncomeBasis(false, receivedIncome, totalIncome);
                },
                accountId, startInclusive, endInclusive,
                accountId, startInclusive, endInclusive,
                accountId,
                accountId, startInclusive, endInclusive,
                accountId,
                accountId,
                accountId, year, month,
                accountId, year, month,
                accountId, startInclusive, endInclusive,
                accountId, startInclusive, endInclusive,
                accountId, year, month, receptionMonth.atDay(1), receptionMonth.atEndOfMonth()
        );
    }

    @Override
    public CashflowSummaryResponse getCashflowSummary(CashflowSummaryQuery query) {
        MapSqlParameterSource params = rangeParams(query.accountId(), query.from(), query.to())
                .addValue("participantId", query.participantId())
                .addValue("categoryId", query.categoryId())
                .addValue("paymentMethodId", query.paymentMethodId());

        String sql = """
                SELECT
                    COALESCE((SELECT SUM(i.amount) FROM incomes i WHERE %s), 0) AS total_income,
                    COALESCE((SELECT SUM(CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount ELSE 0 END) FROM expenses e LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id WHERE %s), 0) AS total_simple_expense_outflow,
                    COALESCE((
                        SELECT SUM(dp.amount)
                        FROM debt_payments dp
                        JOIN debts debt ON debt.account_id = dp.account_id AND debt.id = dp.debt_id
                        LEFT JOIN expenses origin ON origin.account_id = debt.account_id AND origin.id = debt.origin_expense_id
                        LEFT JOIN expenses rec ON rec.account_id = dp.account_id AND rec.reconciled_debt_payment_id = dp.id
                        WHERE %s
                    ), 0) AS total_debt_payment_outflow,
                    COALESCE((
                        SELECT SUM(dp.amount)
                        FROM debt_payments dp
                        JOIN debts debt ON debt.account_id = dp.account_id AND debt.id = dp.debt_id
                        LEFT JOIN expenses origin ON origin.account_id = debt.account_id AND origin.id = debt.origin_expense_id
                        LEFT JOIN expenses rec ON rec.account_id = dp.account_id AND rec.reconciled_debt_payment_id = dp.id
                        WHERE %s
                    ), 0) AS total_debt_payment_already_withheld
                """.formatted(
                incomeFilter("i", null, true, query.categoryId(), query.participantId()),
                cashSimpleExpenseFilter("e", query.categoryId(), query.paymentMethodId(), query.participantId()),
                debtPaymentFilter(CASH_OUTFLOW_TREATMENT, query.categoryId(), query.paymentMethodId(), query.participantId()),
                debtPaymentFilter(ALREADY_WITHHELD_TREATMENT, query.categoryId(), query.paymentMethodId(), query.participantId())
        );

        ReconciliationSummary reconciliation = reconciliationSummary(query.accountId(), query.from(), query.to(), query.categoryId(), query.paymentMethodId(), query.participantId());
        return namedJdbcTemplate.queryForObject(sql, params, (rs, rowNum) -> {
            BigDecimal totalIncome = money(rs, "total_income");
            BigDecimal simpleOutflow = money(rs, "total_simple_expense_outflow");
            BigDecimal debtOutflow = money(rs, "total_debt_payment_outflow");
            BigDecimal totalOutflow = simpleOutflow.add(debtOutflow);
            return new CashflowSummaryResponse(
                    query.accountId(),
                    query.from(),
                    query.to(),
                    totalIncome,
                    simpleOutflow,
                    debtOutflow,
                    totalOutflow,
                    totalIncome.subtract(totalOutflow),
                    money(rs, "total_debt_payment_already_withheld"),
                    reconciliation,
                    Instant.now()
            );
        });
    }

    @Override
    public ExpenseSummaryResponse getExpenseSummary(ExpenseSummaryQuery query) {
        MapSqlParameterSource params = expenseParams(query.accountId(), query.from(), query.to(), query.categoryId(), query.paymentMethodId(), query.participantId())
                .addValue("expenseType", enumName(query.expenseType()))
                .addValue("paymentState", enumName(query.paymentState()))
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT
                    COALESCE(SUM(CASE WHEN e.expense_type = 'SIMPLE' THEN e.amount ELSE 0 END), 0) AS total_simple_expenses,
                    COALESCE(SUM(CASE WHEN e.expense_type = 'INSTALLMENT' THEN e.amount ELSE 0 END), 0) AS total_installment_purchases,
                    COALESCE(SUM(e.amount), 0) AS total_expenses_conceptual,
                    COALESCE(COUNT(e.id), 0) AS expenses_count
                FROM expenses e
                WHERE %s
                """.formatted(expenseFilter("e", query.status(), true, query.categoryId(), query.paymentMethodId(), query.participantId(), query.paymentState(), query.expenseType()));

        return namedJdbcTemplate.queryForObject(sql, params, (rs, rowNum) -> new ExpenseSummaryResponse(
                query.accountId(),
                query.from(),
                query.to(),
                money(rs, "total_simple_expenses"),
                money(rs, "total_installment_purchases"),
                money(rs, "total_expenses_conceptual"),
                count(rs, "expenses_count"),
                Instant.now()
        ));
    }

    @Override
    public List<CashflowItem> getCashflow(Long accountId, LocalDate from, LocalDate to, CashflowGroupBy groupBy, Long participantId) {
        return cashflow(accountId, from, to, participantId, column -> periodStartExpression(column, groupBy), periodLabelExpression(groupBy));
    }

    @Override
    public List<CashflowItem> getCashflowByCycles(Long accountId, LocalDate from, LocalDate to, Long participantId, List<ResolvedPeriod> periods) {
        // each date maps to the first day of its cycle's label month (the label is the month of closing); the periods are resolved by the domain
        // and cover [from, to], so the CASE always matches. Dates are rendered from LocalDate (ISO), never from user text.
        return cashflow(accountId, from, to, participantId, column -> cycleExpression(column, periods), periodLabelExpression(CashflowGroupBy.MONTH));
    }

    private List<CashflowItem> cashflow(Long accountId, LocalDate from, LocalDate to, Long participantId, Function<String, String> periodExpression, String periodLabel) {
        MapSqlParameterSource params = rangeParams(accountId, from, to)
                .addValue("participantId", participantId);

        String incomeFilter = incomeFilter("i", null, true, null, participantId);
        String simpleExpenseFilter = cashSimpleExpenseFilter("e", null, null, participantId);
        String debtPaymentFilter = debtPaymentFilter(CASH_OUTFLOW_TREATMENT, null, null, participantId);
        String incomePeriod = periodExpression.apply("i.income_date");
        String expensePeriod = periodExpression.apply("e.expense_date");
        String paymentPeriod = periodExpression.apply("dp.payment_date");

        String sql = """
                SELECT
                    %s AS period,
                    COALESCE(SUM(total_income), 0) AS total_income,
                    COALESCE(SUM(simple_expense_outflow), 0) AS simple_expense_outflow,
                    COALESCE(SUM(debt_payment_outflow), 0) AS debt_payment_outflow
                FROM (
                    SELECT %s AS period_start, SUM(i.amount) AS total_income, 0::numeric AS simple_expense_outflow, 0::numeric AS debt_payment_outflow
                    FROM incomes i
                    WHERE %s
                    GROUP BY period_start
                    UNION ALL
                    SELECT %s AS period_start, 0::numeric AS total_income, SUM(CASE WHEN e.reconciled_debt_payment_id IS NULL THEN e.amount WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount ELSE 0 END) AS simple_expense_outflow, 0::numeric AS debt_payment_outflow
                    FROM expenses e LEFT JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
                    WHERE %s
                    GROUP BY period_start
                    UNION ALL
                    SELECT %s AS period_start, 0::numeric AS total_income, 0::numeric AS simple_expense_outflow, SUM(dp.amount) AS debt_payment_outflow
                    FROM debt_payments dp
                    JOIN debts debt ON debt.account_id = dp.account_id AND debt.id = dp.debt_id
                    LEFT JOIN expenses origin ON origin.account_id = debt.account_id AND origin.id = debt.origin_expense_id
                    LEFT JOIN expenses rec ON rec.account_id = dp.account_id AND rec.reconciled_debt_payment_id = dp.id
                    WHERE %s
                    GROUP BY period_start
                ) cashflow
                GROUP BY period_start
                ORDER BY period_start ASC
                """.formatted(periodLabel, incomePeriod, incomeFilter, expensePeriod, simpleExpenseFilter, paymentPeriod, debtPaymentFilter);

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> cashflowItem(rs));
    }

    @Override
    public List<CategoryAmountItem> getExpensesByCategory(ExpenseBreakdownQuery query) {
        MapSqlParameterSource params = expenseParams(query.accountId(), query.from(), query.to(), query.categoryId(), query.paymentMethodId(), query.participantId())
                .addValue("paymentState", enumName(query.paymentState()))
                .addValue("expenseType", enumName(query.expenseType()))
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT %s AS category_id, %s AS category_name, COALESCE(SUM(e.amount), 0) AS amount, COUNT(e.id) AS movement_count, '%s' AS aggregation_level
                FROM expenses e
                JOIN categories c ON c.account_id = e.account_id AND c.id = e.category_id
                %s
                WHERE %s
                GROUP BY %s, %s
                ORDER BY amount DESC, category_name ASC
                """.formatted(categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()), query.aggregationLevel().name(), categoryParentJoin(query.aggregationLevel()), expenseFilter("e", query.status(), true, query.categoryId(), query.paymentMethodId(), query.participantId(), query.paymentState(), query.expenseType()), categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()));

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> categoryItem(rs));
    }

    @Override
    public List<CategoryAmountItem> getIncomesByCategory(IncomeBreakdownQuery query) {
        MapSqlParameterSource params = rangeParams(query.accountId(), query.from(), query.to())
                .addValue("categoryId", query.categoryId())
                .addValue("participantId", query.participantId())
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT %s AS category_id, %s AS category_name, COALESCE(SUM(i.amount), 0) AS amount, COUNT(i.id) AS movement_count, '%s' AS aggregation_level
                FROM incomes i
                JOIN categories c ON c.account_id = i.account_id AND c.id = i.category_id
                %s
                WHERE %s
                GROUP BY %s, %s
                ORDER BY amount DESC, category_name ASC
                """.formatted(categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()), query.aggregationLevel().name(), categoryParentJoin(query.aggregationLevel()), incomeFilter("i", query.status(), true, query.categoryId(), query.participantId()), categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()));

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> categoryItem(rs));
    }

    @Override
    public List<CategoryAmountItem> getAssignedIncomesByCategory(IncomeBreakdownQuery query, List<com.easyfinance.periods.domain.ResolvedPeriod> windows) {
        MapSqlParameterSource params = rangeParams(query.accountId(), query.from(), query.to())
                .addValue("categoryId", query.categoryId())
                .addValue("participantId", query.participantId())
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT %s AS category_id, %s AS category_name, COALESCE(SUM(i.amount), 0) AS amount, COUNT(i.id) AS movement_count, '%s' AS aggregation_level
                FROM %s i
                JOIN categories c ON c.account_id = i.account_id AND c.id = i.category_id
                %s
                GROUP BY %s, %s
                ORDER BY amount DESC, category_name ASC
                """.formatted(categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()), query.aggregationLevel().name(),
                assignedIncomeSource(windows, query.status(), query.categoryId(), query.participantId()), categoryParentJoin(query.aggregationLevel()),
                categoryIdExpression("c", query.aggregationLevel()), categoryNameExpression("c", query.aggregationLevel()));

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> categoryItem(rs));
    }

    @Override
    public IncomeBridge getIncomeBridge(Long accountId, LocalDate from, LocalDate to, Long categoryId, Long participantId,
                                        com.easyfinance.income.domain.model.IncomeStatus status, List<com.easyfinance.periods.domain.ResolvedPeriod> windows) {
        MapSqlParameterSource params = rangeParams(accountId, from, to)
                .addValue("categoryId", categoryId)
                .addValue("participantId", participantId)
                .addValue("status", enumName(status));
        BigDecimal received = namedJdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(i.amount), 0) FROM incomes i WHERE " + incomeFilter("i", status, true, categoryId, participantId), params, BigDecimal.class);
        BigDecimal assigned = namedJdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(i.amount), 0) FROM " + assignedIncomeSource(windows, status, categoryId, participantId) + " i", params, BigDecimal.class);
        return IncomeBridge.of(received, assigned);
    }

    /**
     * Incomes on the ASSIGNED basis as a derived table (id, account_id, category_id, participant_id, amount). ONE membership criterion for both modes:
     * the income belongs when the start of the window of its effective period lies in [from,to]. {@code windows} are exactly the periods whose start is
     * in the range (from the operative resolver); automatic incomes join the window of their label (reception month + 1, IncomePeriodRule), explicit ones the window of their
     * label. Only integers and ISO dates are rendered.
     */
    private static String assignedIncomeSource(List<com.easyfinance.periods.domain.ResolvedPeriod> windows, Enum<?> status, Long categoryId, Long participantId) {
        String attributes = incomeAttributeFilter("i", status, true, categoryId, participantId);
        String columns = "i.id, i.account_id, i.category_id, i.participant_id, i.amount";
        if (windows == null || windows.isEmpty()) {
            return "(SELECT " + columns + " FROM incomes i WHERE false)";
        }
        String values = windows.stream()
                .map(p -> "(%d, %d, DATE '%s', DATE '%s')".formatted(p.label().getYear(), p.label().getMonthValue(), p.start(), p.end()))
                .collect(java.util.stream.Collectors.joining(", "));
        String join = " JOIN (VALUES " + values + ") ws(y, m, start_date, end_date)";
        String autoLabelY = "EXTRACT(YEAR FROM (date_trunc('month', i.income_date) + interval '1 month'))::int";
        String autoLabelM = "EXTRACT(MONTH FROM (date_trunc('month', i.income_date) + interval '1 month'))::int";
        String automatic = "SELECT " + columns + " FROM incomes i" + join + " ON ws.y = " + autoLabelY + " AND ws.m = " + autoLabelM
                + " WHERE i.account_id = :accountId AND i.assigned_period_year IS NULL" + attributes;
        String explicit = "SELECT " + columns + " FROM incomes i" + join + " ON ws.y = i.assigned_period_year AND ws.m = i.assigned_period_month"
                + " WHERE i.account_id = :accountId" + attributes;
        return "(" + automatic + " UNION ALL " + explicit + ")";
    }

    @Override
    public BigDecimal getAssignedIncomeOfPeriod(Long accountId, Long participantId, com.easyfinance.periods.domain.ResolvedPeriod period) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("accountId", accountId).addValue("participantId", participantId).addValue("status", null)
                .addValue("categoryId", null);
        return namedJdbcTemplate.queryForObject("SELECT COALESCE(SUM(i.amount), 0) FROM " + assignedIncomeSource(List.of(period), null, null, participantId) + " i", params, BigDecimal.class);
    }

    @Override
    public List<PaymentMethodAmountItem> getExpensesByPaymentMethod(ExpenseBreakdownQuery query) {
        MapSqlParameterSource params = expenseParams(query.accountId(), query.from(), query.to(), query.categoryId(), query.paymentMethodId(), query.participantId())
                .addValue("paymentState", enumName(query.paymentState()))
                .addValue("expenseType", enumName(query.expenseType()))
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT pm.id AS payment_method_id, pm.name AS payment_method_name, COALESCE(SUM(e.amount), 0) AS amount, COUNT(e.id) AS movement_count
                FROM expenses e
                JOIN payment_methods pm ON pm.account_id = e.account_id AND pm.id = e.payment_method_id
                WHERE %s
                GROUP BY pm.id, pm.name
                ORDER BY amount DESC, pm.name ASC
                """.formatted(expenseFilter("e", query.status(), true, query.categoryId(), query.paymentMethodId(), query.participantId(), query.paymentState(), query.expenseType()));

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> paymentMethodItem(rs));
    }

    @Override
    public List<PaymentMethodTypeAmountItem> getExpensesByPaymentMethodType(ExpenseBreakdownQuery query) {
        MapSqlParameterSource params = expenseParams(query.accountId(), query.from(), query.to(), query.categoryId(), null, query.participantId())
                .addValue("paymentState", enumName(query.paymentState()))
                .addValue("expenseType", enumName(query.expenseType()))
                .addValue("status", enumName(query.status()));

        String sql = """
                SELECT pm.type AS payment_method_type, COALESCE(SUM(e.amount), 0) AS amount, COUNT(e.id) AS movement_count
                FROM expenses e
                JOIN payment_methods pm ON pm.account_id = e.account_id AND pm.id = e.payment_method_id
                WHERE %s
                GROUP BY pm.type
                ORDER BY amount DESC, pm.type ASC
                """.formatted(expenseFilter("e", query.status(), true, query.categoryId(), null, query.participantId(), query.paymentState(), query.expenseType()));

        return namedJdbcTemplate.query(sql, params, (rs, rowNum) -> paymentMethodTypeItem(rs));
    }

    @Override
    public DebtSummaryResponse getDebtSummary(Long accountId) {
        return jdbcTemplate.queryForObject(
                """
                SELECT
                    COALESCE(SUM(CASE WHEN d.state = 'ACTIVE' THEN 1 ELSE 0 END), 0) AS active_debts_count,
                    COALESCE(SUM(CASE WHEN d.state = 'PAID' THEN 1 ELSE 0 END), 0) AS paid_debts_count,
                    COALESCE(SUM(CASE WHEN d.state = 'CANCELLED' THEN 1 ELSE 0 END), 0) AS cancelled_debts_count,
                    COALESCE(SUM(CASE WHEN d.state <> 'CANCELLED' THEN d.total_amount ELSE 0 END), 0) AS total_debt_amount,
                    COALESCE(SUM(CASE WHEN d.state = 'ACTIVE' THEN d.remaining_amount ELSE 0 END), 0) AS total_remaining_balance,
                    COALESCE((
                        SELECT SUM(dp.amount)
                        FROM debt_payments dp
                        JOIN debts paid_debt ON paid_debt.account_id = dp.account_id AND paid_debt.id = dp.debt_id
                        WHERE dp.account_id = ?
                          AND dp.status = 'ACTIVE'
                          AND paid_debt.state <> 'CANCELLED'
                    ), 0) AS total_paid_amount,
                    COALESCE(SUM(CASE WHEN d.state <> 'CANCELLED' AND d.source_type = 'MANUAL' THEN 1 ELSE 0 END), 0) AS manual_debts_count,
                    COALESCE(SUM(CASE WHEN d.state <> 'CANCELLED' AND d.source_type = 'INSTALLMENT_EXPENSE' THEN 1 ELSE 0 END), 0) AS installment_expense_debts_count
                FROM debts d
                WHERE d.account_id = ?
                """,
                (rs, rowNum) -> new DebtSummaryResponse(
                        accountId,
                        count(rs, "active_debts_count"),
                        count(rs, "paid_debts_count"),
                        count(rs, "cancelled_debts_count"),
                        money(rs, "total_debt_amount"),
                        money(rs, "total_remaining_balance"),
                        money(rs, "total_paid_amount"),
                        count(rs, "manual_debts_count"),
                        count(rs, "installment_expense_debts_count")
                ),
                accountId,
                accountId
        );
    }

    @Override
    public DebtAnalyticsResponse getDebtAnalytics(DebtAnalyticsQuery query) {
        MapSqlParameterSource params = rangeParams(query.accountId(), query.from(), query.to())
                .addValue("categoryId", query.categoryId())
                .addValue("paymentMethodId", query.paymentMethodId());
        String stateFilter = query.state() == DebtAnalyticsState.ALL ? "1 = 1" : "d.state = :state";
        String participantFilter = query.participantId() == null ? "1 = 1" : "d.participant_id = :participantId";
        if (query.state() != DebtAnalyticsState.ALL) {
            params.addValue("state", query.state().name());
        }
        if (query.participantId() != null) {
            params.addValue("participantId", query.participantId());
        }
        String selected = """
                SELECT d.* FROM debts d
                WHERE d.account_id = :accountId
                  AND (%s)
                  AND (%s)
                  AND (d.state <> 'CANCELLED' OR EXISTS (SELECT 1 FROM debt_payments x WHERE x.account_id=d.account_id AND x.debt_id=d.id AND x.status='ACTIVE' AND x.payment_date BETWEEN :from AND :to))
                """.formatted(stateFilter, participantFilter);
        String paymentWhere = "dp.account_id = :accountId AND dp.status = 'ACTIVE' AND dp.payment_date BETWEEN :from AND :to"
                + " AND EXISTS (SELECT 1 FROM debts sd WHERE sd.account_id = dp.account_id AND sd.id = dp.debt_id"
                + (query.state() == DebtAnalyticsState.ALL ? "" : " AND sd.state = :state")
                + (query.participantId() == null ? "" : " AND sd.participant_id = :participantId AND dp.participant_id = :participantId")
                + ")"
                + (query.categoryId() == null && query.paymentMethodId() == null ? "" : " AND EXISTS (SELECT 1 FROM debts dd LEFT JOIN expenses oe ON oe.account_id=dd.account_id AND oe.id=dd.origin_expense_id WHERE dd.account_id=dp.account_id AND dd.id=dp.debt_id"
                + (query.categoryId() == null ? "" : " AND oe.category_id=:categoryId") + (query.paymentMethodId() == null ? "" : " AND oe.payment_method_id=:paymentMethodId") + ")");
        DebtAnalyticsSummary summary = namedJdbcTemplate.queryForObject("""
                WITH selected AS (%s), payments AS (SELECT dp.debt_id, COALESCE(SUM(dp.capital_amount),0) capital, COALESCE(SUM(dp.interest_amount),0) interest, COALESCE(SUM(dp.amount),0) total FROM debt_payments dp WHERE %s GROUP BY dp.debt_id)
                SELECT COALESCE(SUM(s.total_amount),0) original_amount, COALESCE(SUM(s.remaining_amount),0) remaining_amount,
                  COALESCE(SUM(p.capital),0) capital_paid, COALESCE(SUM(p.interest),0) interest_paid, COALESCE(SUM(p.total),0) total_paid,
                  COALESCE(SUM(CASE WHEN s.state='ACTIVE' THEN 1 ELSE 0 END),0) active_count, COALESCE(SUM(CASE WHEN s.state='PAID' THEN 1 ELSE 0 END),0) paid_count,
                  COALESCE(SUM(CASE WHEN s.state='CANCELLED' THEN 1 ELSE 0 END),0) cancelled_count, COUNT(s.id) debts_count
                FROM selected s LEFT JOIN payments p ON p.debt_id=s.id
                """.formatted(selected, paymentWhere), params, (rs, n) -> new DebtAnalyticsSummary(money(rs,"original_amount"), money(rs,"remaining_amount"), money(rs,"capital_paid"), money(rs,"interest_paid"), money(rs,"total_paid"), count(rs,"active_count"), count(rs,"paid_count"), count(rs,"cancelled_count"), count(rs,"debts_count")));
        String period = periodStartExpression("dp.payment_date", query.groupBy());
        List<DebtAnalyticsPeriod> periods = namedJdbcTemplate.query("""
                SELECT to_char(%s, '%s') period, COALESCE(SUM(dp.capital_amount),0) capital_paid, COALESCE(SUM(dp.interest_amount),0) interest_paid, COALESCE(SUM(dp.amount),0) total_paid
                FROM debt_payments dp WHERE %s GROUP BY %s ORDER BY %s
                """.formatted(period, query.groupBy() == CashflowGroupBy.MONTH ? "YYYY-MM" : "YYYY-MM-DD", paymentWhere, period, period), params,
                (rs,n) -> new DebtAnalyticsPeriod(rs.getString("period"), money(rs,"capital_paid"), money(rs,"interest_paid"), money(rs,"total_paid")));
        List<DebtAnalyticsDebt> debts = namedJdbcTemplate.query("""
                WITH selected AS (%s), payments AS (SELECT dp.debt_id, COALESCE(SUM(dp.capital_amount),0) capital, COALESCE(SUM(dp.interest_amount),0) interest, COALESCE(SUM(dp.amount),0) total, COUNT(dp.id) payments_count FROM debt_payments dp WHERE %s GROUP BY dp.debt_id)
                SELECT s.id debt_id, s.name, s.state, s.total_amount original_amount, COALESCE(p.capital,0) capital_paid, COALESCE(p.interest,0) interest_paid, COALESCE(p.total,0) total_paid, s.remaining_amount,
                  CASE WHEN s.total_amount=0 THEN 0 ELSE ROUND(COALESCE(p.total,0)*100/s.total_amount,2) END paid_percentage, COALESCE(p.payments_count,0) payments_count
                FROM selected s LEFT JOIN payments p ON p.debt_id=s.id ORDER BY s.name
                """.formatted(selected, paymentWhere), params, (rs,n) -> new DebtAnalyticsDebt(rs.getLong("debt_id"), rs.getString("name"), rs.getString("state"), money(rs,"original_amount"), money(rs,"capital_paid"), money(rs,"interest_paid"), money(rs,"total_paid"), money(rs,"remaining_amount"), money(rs,"paid_percentage"), count(rs,"payments_count")));
        return new DebtAnalyticsResponse(query.accountId(), query.from(), query.to(), query.groupBy(), query.state(), summary, periods, debts, Instant.now());
    }

    @Override
    public BudgetSummaryResponse getBudgetSummary(Long accountId, Integer year, Integer month) {
        // EF-07: the execution range is the budget's own immutable snapshot (budgets.period_start/period_end), never derived from (year, month)
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("year", year)
                .addValue("month", month);
        return namedJdbcTemplate.query(
                """
                WITH budget_row AS (
                    SELECT b.id, b.period_type, b.period_start, b.period_end
                    FROM budgets b
                    WHERE b.account_id = :accountId
                      AND b.year = :year
                      AND b.month = :month
                ),
                manual_categories AS (
                    SELECT DISTINCT sb.category_id
                    FROM sub_budgets sb
                    JOIN budget_row b ON b.id = sb.budget_id
                    WHERE sb.account_id = :accountId
                      AND sb.status = 'ACTIVE'
                      AND sb.source_type = 'MANUAL'
                      AND sb.category_id IS NOT NULL
                ),
                manual_budget AS (
                    SELECT COALESCE(SUM(sb.planned_amount), 0) AS expected_amount
                    FROM sub_budgets sb
                    JOIN budget_row b ON b.id = sb.budget_id
                    WHERE sb.account_id = :accountId
                      AND sb.status = 'ACTIVE'
                      AND sb.source_type = 'MANUAL'
                ),
                manual_execution AS (
                    SELECT COALESCE(SUM(e.amount), 0) AS paid_amount
                    FROM expenses e
                    JOIN budget_row br ON TRUE
                    WHERE e.account_id = :accountId
                      AND e.expense_date BETWEEN br.period_start AND br.period_end
                      AND e.status = 'ACTIVE'
                      AND e.expense_type = 'SIMPLE'
                      AND e.source_type IN ('MANUAL', 'IMPORT')
                      AND EXISTS (
                          SELECT 1
                          FROM manual_categories mc
                          WHERE mc.category_id = e.category_id
                      )
                ),
                impact_budget AS (
                    SELECT
                        COALESCE(SUM(CASE WHEN bi.status IN ('ACTIVE', 'PAID') THEN bi.expected_amount ELSE 0 END), 0) AS expected_amount,
                        COALESCE(SUM(CASE WHEN bi.status IN ('ACTIVE', 'PAID') THEN bi.paid_amount ELSE 0 END), 0) AS paid_amount,
                        COALESCE(COUNT(bi.id), 0) AS impacts_count,
                        COALESCE(SUM(CASE WHEN bi.status = 'PAID' THEN 1 ELSE 0 END), 0) AS paid_impacts_count,
                        COALESCE(SUM(CASE WHEN bi.status = 'ACTIVE' THEN 1 ELSE 0 END), 0) AS active_impacts_count
                    FROM budget_impacts bi
                    JOIN debts bd ON bd.account_id = bi.account_id AND bd.id = bi.debt_id
                    JOIN budget_row b ON b.id = bi.budget_id
                    WHERE bi.account_id = :accountId
                      AND (bd.state <> 'PAID' OR COALESCE((SELECT MIN(dp.payment_date) FROM debt_payments dp WHERE dp.account_id=bd.account_id AND dp.debt_id=bd.id AND dp.status='ACTIVE' AND (SELECT COALESCE(SUM(dp2.capital_amount),0) FROM debt_payments dp2 WHERE dp2.account_id=bd.account_id AND dp2.debt_id=bd.id AND dp2.status='ACTIVE' AND (dp2.payment_date < dp.payment_date OR (dp2.payment_date=dp.payment_date AND dp2.id<=dp.id))) >= bd.total_amount), DATE '9999-12-31') >= b.period_start)
                ),
                sub_budget_count AS (
                    SELECT COALESCE(COUNT(sb.id), 0) AS sub_budgets_count
                    FROM sub_budgets sb
                    JOIN budget_row b ON b.id = sb.budget_id
                    WHERE sb.account_id = :accountId
                      AND sb.status = 'ACTIVE'
                )
                SELECT
                    b.id AS budget_id,
                    b.period_type AS period_type,
                    b.period_start AS period_start,
                    b.period_end AS period_end,
                    COALESCE(mb.expected_amount, 0) + COALESCE(ib.expected_amount, 0) AS expected_amount,
                    COALESCE(me.paid_amount, 0) + COALESCE(ib.paid_amount, 0) AS paid_amount,
                    COALESCE(ib.impacts_count, 0) AS impacts_count,
                    COALESCE(ib.paid_impacts_count, 0) AS paid_impacts_count,
                    COALESCE(ib.active_impacts_count, 0) AS active_impacts_count,
                    COALESCE(sbc.sub_budgets_count, 0) AS sub_budgets_count
                FROM budget_row b
                CROSS JOIN manual_budget mb
                CROSS JOIN manual_execution me
                CROSS JOIN impact_budget ib
                CROSS JOIN sub_budget_count sbc
                """,
                params,
                rs -> {
                    if (!rs.next()) {
                        return zeroBudgetSummary(accountId, year, month);
                    }
                    BigDecimal expected = money(rs, "expected_amount");
                    BigDecimal paid = money(rs, "paid_amount");
                    return new BudgetSummaryResponse(
                            accountId,
                            year,
                            month,
                            rs.getLong("budget_id"),
                            expected,
                            paid,
                            expected.subtract(paid),
                            count(rs, "impacts_count"),
                            count(rs, "paid_impacts_count"),
                            count(rs, "active_impacts_count"),
                            count(rs, "sub_budgets_count"),
                            rs.getString("period_type"),
                            rs.getObject("period_start", LocalDate.class),
                            rs.getObject("period_end", LocalDate.class)
                    );
                }
        );
    }

    @Override
    public Optional<BudgetPeriodSnapshot> findBudgetPeriod(Long accountId, Integer year, Integer month) {
        return jdbcTemplate.query("SELECT period_type, period_start, period_end FROM budgets WHERE account_id = ? AND year = ? AND month = ?",
                (rs, n) -> new BudgetPeriodSnapshot(rs.getString("period_type"), rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class)),
                accountId, year, month).stream().findFirst();
    }

    @Override
    public List<BudgetVsExpensesCategoryItem> getBudgetVsExpensesByCategory(Long accountId, Integer year, Integer month, LocalDate from, LocalDate to) {
        MapSqlParameterSource params = rangeParams(accountId, from, to)
                .addValue("year", year)
                .addValue("month", month);

        String budgetSql = """
                SELECT
                    c.id AS category_id,
                    c.name AS category_name,
                    COALESCE(SUM(sb.planned_amount), 0) AS amount
                FROM budgets b
                JOIN sub_budgets sb ON sb.account_id = b.account_id AND sb.budget_id = b.id
                JOIN categories c ON c.account_id = sb.account_id AND c.id = sb.category_id
                WHERE b.account_id = :accountId
                  AND b.year = :year
                  AND b.month = :month
                  AND sb.status = 'ACTIVE'
                  AND sb.source_type = 'MANUAL'
                  AND sb.category_id IS NOT NULL
                GROUP BY c.id, c.name
                """;

        String spentSql = """
                SELECT c.id AS category_id, c.name AS category_name, COALESCE(SUM(e.amount), 0) AS amount
                FROM expenses e
                JOIN categories c ON c.account_id = e.account_id AND c.id = e.category_id
                WHERE %s
                GROUP BY c.id, c.name
                """.formatted(expenseFilter("e", null, true, null, null, null, null, null));

        Map<Long, BudgetVsExpensesAccumulator> items = new LinkedHashMap<>();
        namedJdbcTemplate.query(budgetSql, params, rs -> {
            BudgetVsExpensesAccumulator item = accumulator(items, rs);
            item.budgetedAmount = money(rs, "amount");
        });
        namedJdbcTemplate.query(spentSql, params, rs -> {
            BudgetVsExpensesAccumulator item = accumulator(items, rs);
            item.spentAmount = money(rs, "amount");
        });

        return items.values().stream()
                .map(BudgetVsExpensesAccumulator::toItem)
                .sorted(Comparator.comparing(BudgetVsExpensesCategoryItem::spentAmount).reversed()
                        .thenComparing(BudgetVsExpensesCategoryItem::categoryName))
                .toList();
    }

    private static BudgetSummaryResponse zeroBudgetSummary(Long accountId, Integer year, Integer month) {
        return new BudgetSummaryResponse(accountId, year, month, null, ZERO, ZERO, ZERO, 0L, 0L, 0L, 0L);
    }

    private static MapSqlParameterSource rangeParams(Long accountId, LocalDate from, LocalDate to) {
        return new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("from", from)
                .addValue("to", to);
    }

    private static MapSqlParameterSource expenseParams(
            Long accountId,
            LocalDate from,
            LocalDate to,
            Long categoryId,
            Long paymentMethodId,
            Long participantId
    ) {
        return rangeParams(accountId, from, to)
                .addValue("categoryId", categoryId)
                .addValue("paymentMethodId", paymentMethodId)
                .addValue("participantId", participantId);
    }

    /**
     * EF-03 informational figures. Expense-based figures use the original expense's date and attributes
     * (category, payment method, participant); the payment-above-expense figure uses the payment date. All values are
     * non-negative and each has one meaning (see {@link ReconciliationSummary}).
     */
    private ReconciliationSummary reconciliationSummary(
            Long accountId, LocalDate from, LocalDate to, Long categoryId, Long paymentMethodId, Long participantId
    ) {
        MapSqlParameterSource params = rangeParams(accountId, from, to)
                .addValue("categoryId", categoryId)
                .addValue("paymentMethodId", paymentMethodId)
                .addValue("participantId", participantId);
        String attributes = (categoryId == null ? "" : " AND e.category_id = :categoryId")
                + (paymentMethodId == null ? "" : " AND e.payment_method_id = :paymentMethodId")
                + (participantId == null ? "" : " AND e.participant_id = :participantId");
        String sql = """
                SELECT
                    COALESCE(SUM(CASE WHEN e.expense_date BETWEEN :from AND :to THEN e.amount ELSE 0 END), 0) AS reconciled_expenses,
                    COALESCE(SUM(CASE WHEN e.expense_date BETWEEN :from AND :to THEN
                        e.amount - CASE WHEN e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount ELSE 0 END
                        ELSE 0 END), 0) AS cash_duplicate_removed,
                    COALESCE(SUM(CASE WHEN e.expense_date BETWEEN :from AND :to AND e.reconciliation_difference_treatment = 'PAYMENT_PLUS_EXCESS' THEN e.amount - rp.amount ELSE 0 END), 0) AS excess_paid,
                    COALESCE(SUM(CASE WHEN e.expense_date BETWEEN :from AND :to AND e.reconciliation_difference_treatment = 'PAYMENT_ONLY' AND e.amount > rp.amount THEN e.amount - rp.amount ELSE 0 END), 0) AS record_difference,
                    COALESCE(SUM(CASE WHEN rp.payment_date BETWEEN :from AND :to AND rp.amount > e.amount THEN rp.amount - e.amount ELSE 0 END), 0) AS payment_above_expense
                FROM expenses e
                JOIN debt_payments rp ON rp.account_id = e.account_id AND rp.id = e.reconciled_debt_payment_id
                WHERE e.account_id = :accountId
                  AND e.status = 'ACTIVE'
                  AND e.reconciled_debt_payment_id IS NOT NULL
                  AND rp.status = 'ACTIVE'
                  AND (e.expense_date BETWEEN :from AND :to OR rp.payment_date BETWEEN :from AND :to)
                """ + attributes;
        return namedJdbcTemplate.queryForObject(sql, params, (rs, rowNum) -> new ReconciliationSummary(
                money(rs, "reconciled_expenses"),
                money(rs, "cash_duplicate_removed"),
                money(rs, "excess_paid"),
                money(rs, "record_difference"),
                money(rs, "payment_above_expense")
        ));
    }

    private static String incomeFilter(String alias, Enum<?> status, boolean defaultActive, Long categoryId, Long participantId) {
        return alias + ".account_id = :accountId AND " + alias + ".income_date BETWEEN :from AND :to"
                + incomeAttributeFilter(alias, status, defaultActive, categoryId, participantId);
    }

    private static String incomeAttributeFilter(String alias, Enum<?> status, boolean defaultActive, Long categoryId, Long participantId) {
        StringBuilder filter = new StringBuilder();
        if (status != null) {
            filter.append(" AND ").append(alias).append(".status = :status");
        } else if (defaultActive) {
            filter.append(" AND ").append(alias).append(".status = 'ACTIVE'");
        }
        if (categoryId != null) {
            filter.append(" AND ").append(alias).append(".category_id = :categoryId");
        }
        if (participantId != null) {
            filter.append(" AND ").append(alias).append(".participant_id = :participantId");
        }
        return filter.toString();
    }

    private static String cashSimpleExpenseFilter(String alias, Long categoryId, Long paymentMethodId, Long participantId) {
        StringBuilder filter = new StringBuilder(alias)
                .append(".account_id = :accountId AND ")
                .append(alias)
                .append(".expense_date BETWEEN :from AND :to")
                .append(" AND ").append(alias).append(".status = 'ACTIVE'")
                .append(" AND ").append(alias).append(".expense_type = 'SIMPLE'")
                .append(" AND ").append(alias).append(".payment_state = 'PAID'")
                .append(" AND ").append(alias).append(".source_type <> 'DEBT_PAYMENT'");
        if (categoryId != null) {
            filter.append(" AND ").append(alias).append(".category_id = :categoryId");
        }
        if (paymentMethodId != null) {
            filter.append(" AND ").append(alias).append(".payment_method_id = :paymentMethodId");
        }
        if (participantId != null) {
            filter.append(" AND ").append(alias).append(".participant_id = :participantId");
        }
        return filter.toString();
    }

    private static final String CASH_OUTFLOW_TREATMENT = "CASH_OUTFLOW";
    private static final String ALREADY_WITHHELD_TREATMENT = "ALREADY_WITHHELD";

    /**
     * Debt payments that count as an additional cash outflow use CASH_OUTFLOW; payments already withheld from the
     * registered income (ALREADY_WITHHELD) are excluded from cash outflow but still count in debt indicators.
     */
    private static String debtPaymentFilter(String cashflowTreatment, Long categoryId, Long paymentMethodId, Long participantId) {
        StringBuilder filter = new StringBuilder()
                .append("dp.account_id = :accountId")
                .append(" AND dp.status = 'ACTIVE'")
                .append(" AND dp.cashflow_treatment = '").append(cashflowTreatment).append("'")
                .append(" AND dp.payment_date BETWEEN :from AND :to")
                .append(" AND debt.state <> 'CANCELLED'");
        // EF-03: a reconciled payment is attributed (participant, category, payment method) to its original expense.
        // CASE (not COALESCE) so a reconciled expense is never replaced by the payment's/origin's attributes.
        if (participantId != null) {
            filter.append(" AND (CASE WHEN rec.id IS NOT NULL THEN rec.participant_id ELSE dp.participant_id END) = :participantId");
        }
        if (categoryId != null) {
            filter.append(" AND (CASE WHEN rec.id IS NOT NULL THEN rec.category_id ELSE origin.category_id END) = :categoryId");
        }
        if (paymentMethodId != null) {
            filter.append(" AND (CASE WHEN rec.id IS NOT NULL THEN rec.payment_method_id ELSE origin.payment_method_id END) = :paymentMethodId");
        }
        return filter.toString();
    }

    private static String expenseFilter(
            String alias,
            Enum<?> status,
            boolean defaultActive,
            Long categoryId,
            Long paymentMethodId,
            Long participantId,
            Enum<?> paymentState,
            Enum<?> expenseType
    ) {
        StringBuilder filter = new StringBuilder(alias)
                .append(".account_id = :accountId AND ")
                .append(alias)
                .append(".expense_date BETWEEN :from AND :to")
                // EF-03: the original expense is the conceptual representative of a reconciled operation; the expense
                // generated from the reconciled payment is excluded to avoid counting it twice.
                .append(" AND NOT EXISTS (SELECT 1 FROM expenses rx WHERE rx.account_id = ").append(alias)
                .append(".account_id AND rx.reconciled_debt_payment_id = ").append(alias)
                .append(".source_debt_payment_id AND rx.status = 'ACTIVE')");
        if (status != null) {
            filter.append(" AND ").append(alias).append(".status = :status");
        } else if (defaultActive) {
            filter.append(" AND ").append(alias).append(".status = 'ACTIVE'");
        }
        if (categoryId != null) {
            filter.append(" AND ").append(alias).append(".category_id = :categoryId");
        }
        if (paymentMethodId != null) {
            filter.append(" AND ").append(alias).append(".payment_method_id = :paymentMethodId");
        }
        if (participantId != null) {
            filter.append(" AND ").append(alias).append(".participant_id = :participantId");
        }
        if (paymentState != null) {
            filter.append(" AND ").append(alias).append(".payment_state = :paymentState");
        }
        if (expenseType != null) {
            filter.append(" AND ").append(alias).append(".expense_type = :expenseType");
        }
        return filter.toString();
    }

    private static String periodStartExpression(String column, CashflowGroupBy groupBy) {
        return switch (groupBy) {
            case DAY -> column;
            case WEEK -> "date_trunc('week', " + column + ")::date";
            case MONTH -> "date_trunc('month', " + column + ")::date";
            case CYCLE -> throw new IllegalArgumentException("groupBy=CYCLE is resolved with cycleExpression");
        };
    }

    private static String cycleExpression(String column, List<ResolvedPeriod> periods) {
        StringBuilder expression = new StringBuilder("(CASE");
        for (ResolvedPeriod period : periods) {
            expression.append(" WHEN ").append(column).append(" BETWEEN DATE '").append(period.start()).append("' AND DATE '").append(period.end())
                    .append("' THEN DATE '").append(period.label().atDay(1)).append('\'');
        }
        return expression.append(" END)").toString();
    }

    private static String periodLabelExpression(CashflowGroupBy groupBy) {
        return switch (groupBy) {
            case DAY, WEEK -> "to_char(period_start, 'YYYY-MM-DD')";
            case MONTH, CYCLE -> "to_char(period_start, 'YYYY-MM')";
        };
    }

    private static String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static CategoryAmountItem categoryItem(ResultSet rs) throws SQLException {
        return new CategoryAmountItem(
                rs.getLong("category_id"),
                rs.getString("category_name"),
                money(rs, "amount"),
                count(rs, "movement_count"),
                rs.getString("aggregation_level")
        );
    }

    private static String categoryParentJoin(com.easyfinance.analytics.application.query.CategoryAggregationLevel level) {
        return level == com.easyfinance.analytics.application.query.CategoryAggregationLevel.ROOT
                || level == com.easyfinance.analytics.application.query.CategoryAggregationLevel.TREE
                ? "LEFT JOIN categories p ON p.account_id = c.account_id AND p.id = c.parent_category_id"
                : "";
    }

    private static String categoryIdExpression(String alias, com.easyfinance.analytics.application.query.CategoryAggregationLevel level) {
        return level == com.easyfinance.analytics.application.query.CategoryAggregationLevel.ROOT ? "COALESCE(p.id, c.id)" : alias + ".id";
    }

    private static String categoryNameExpression(String alias, com.easyfinance.analytics.application.query.CategoryAggregationLevel level) {
        if (level == com.easyfinance.analytics.application.query.CategoryAggregationLevel.ROOT) {
            return "COALESCE(p.name, c.name)";
        }
        if (level == com.easyfinance.analytics.application.query.CategoryAggregationLevel.TREE) {
            return "CASE WHEN p.id IS NULL THEN c.name ELSE p.name || ' › ' || c.name END";
        }
        return alias + ".name";
    }

    private static PaymentMethodAmountItem paymentMethodItem(ResultSet rs) throws SQLException {
        return new PaymentMethodAmountItem(
                rs.getLong("payment_method_id"),
                rs.getString("payment_method_name"),
                money(rs, "amount"),
                count(rs, "movement_count")
        );
    }

    private static PaymentMethodTypeAmountItem paymentMethodTypeItem(ResultSet rs) throws SQLException {
        return new PaymentMethodTypeAmountItem(
                rs.getString("payment_method_type"),
                money(rs, "amount"),
                count(rs, "movement_count")
        );
    }

    private static CashflowItem cashflowItem(ResultSet rs) throws SQLException {
        BigDecimal totalIncome = money(rs, "total_income");
        BigDecimal simpleOutflow = money(rs, "simple_expense_outflow");
        BigDecimal debtOutflow = money(rs, "debt_payment_outflow");
        BigDecimal totalOutflow = simpleOutflow.add(debtOutflow);
        return new CashflowItem(
                rs.getString("period"),
                totalIncome,
                simpleOutflow,
                debtOutflow,
                totalOutflow,
                totalIncome.subtract(totalOutflow)
        );
    }

    private static BigDecimal money(ResultSet rs, String column) throws SQLException {
        BigDecimal value = rs.getBigDecimal(column);
        return value == null ? ZERO : value.setScale(2);
    }

    private static Long count(ResultSet rs, String column) throws SQLException {
        return rs.getLong(column);
    }

    private static BudgetVsExpensesAccumulator accumulator(Map<Long, BudgetVsExpensesAccumulator> items, ResultSet rs) throws SQLException {
        Long categoryId = rs.getLong("category_id");
        BudgetVsExpensesAccumulator item = items.get(categoryId);
        if (item == null) {
            item = new BudgetVsExpensesAccumulator(categoryId, rs.getString("category_name"));
            items.put(categoryId, item);
        }
        return item;
    }

    private static final class BudgetVsExpensesAccumulator {
        private final Long categoryId;
        private final String categoryName;
        private BigDecimal budgetedAmount = ZERO;
        private BigDecimal spentAmount = ZERO;

        private BudgetVsExpensesAccumulator(Long categoryId, String categoryName) {
            this.categoryId = categoryId;
            this.categoryName = categoryName;
        }

        private BudgetVsExpensesCategoryItem toItem() {
            return new BudgetVsExpensesCategoryItem(
                    categoryId,
                    categoryName,
                    budgetedAmount,
                    spentAmount,
                    budgetedAmount.subtract(spentAmount),
                    executionPercentage()
            );
        }

        private BigDecimal executionPercentage() {
            if (budgetedAmount.signum() > 0) {
                return spentAmount.multiply(new BigDecimal("100")).divide(budgetedAmount, 2, RoundingMode.HALF_UP);
            }
            if (spentAmount.signum() > 0) {
                return null;
            }
            return ZERO;
        }
    }
}
