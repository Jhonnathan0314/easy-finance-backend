package com.easyfinance.financialreport.application.usecase;

import com.easyfinance.financialflows.application.response.FlowViews;
import com.easyfinance.financialflows.application.usecase.FinancialFlowsUseCase;
import com.easyfinance.financialreport.application.port.in.FinancialReportQueryPort;
import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;
import com.easyfinance.financialreport.application.response.FinancialReportView.Section;
import com.easyfinance.financialreport.application.response.FinancialReportView.Warning;
import com.easyfinance.financialreport.application.response.FinancialReportView.Source;
import com.easyfinance.forecasts.application.response.ForecastViews;
import com.easyfinance.forecasts.application.usecase.ForecastUseCase;
import com.easyfinance.analytics.application.port.out.AnalyticsQueryPort;
import com.easyfinance.analytics.application.query.CategoryAggregationLevel;
import com.easyfinance.analytics.application.query.ExpenseBreakdownQuery;
import com.easyfinance.analytics.application.query.IncomeBreakdownQuery;
import com.easyfinance.assets.application.usecase.AssetUseCase;
import com.easyfinance.funds.application.usecase.FundQueryUseCase;
import com.easyfinance.receivables.application.usecase.ReceivableUseCase;
import com.easyfinance.savings.application.usecase.SavingsGoalUseCase;
import com.easyfinance.projects.application.usecase.ProjectUseCase;
import com.easyfinance.shared.application.CardObligationsPort;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.easyfinance.liquidity.application.service.LiquidityContext;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** EF-19 consolidated read model. It delegates financial arithmetic to EF-09/EF-17. */
@Service
public class FinancialReportQueryUseCase implements FinancialReportQueryPort {
    private static final int MAX_ROWS = 10000;
    private final FinancialFlowsUseCase flows;
    private final ForecastUseCase forecast;
    private final LiquidityContext ctx;
    private final PeriodResolutionService periods;
    private final JdbcTemplate jdbc;
    private final AnalyticsQueryPort analytics;
    private final FundQueryUseCase funds;
    private final SavingsGoalUseCase goals;
    private final ReceivableUseCase receivables;
    private final AssetUseCase assets;
    private final ProjectUseCase projects;
    private final CardObligationsPort cards;
    private final ObjectMapper mapper;

    public FinancialReportQueryUseCase(FinancialFlowsUseCase flows, ForecastUseCase forecast, LiquidityContext ctx,
                                       PeriodResolutionService periods, JdbcTemplate jdbc, AnalyticsQueryPort analytics,
                                       FundQueryUseCase funds, SavingsGoalUseCase goals, ReceivableUseCase receivables,
                                       AssetUseCase assets, ProjectUseCase projects, CardObligationsPort cards, ObjectMapper mapper) {
        this.flows = flows; this.forecast = forecast; this.ctx = ctx; this.periods = periods; this.jdbc = jdbc;
        this.analytics = analytics; this.funds = funds; this.goals = goals; this.receivables = receivables; this.assets = assets; this.projects = projects; this.cards = cards; this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FinancialReportView query(FinancialReportQuery r) {
        validate(r);
        ctx.reader(r.accountId());
        LocalDate asOf = r.asOf() == null ? ctx.today() : r.asOf();
        PeriodType type = r.periodType() == null ? PeriodType.CALENDAR_MONTH : r.periodType();
        var resolved = periods.resolver(r.accountId(), type, r.cycleStartDay()).covering(r.from(), r.to());
        var economic = flows.flows(r.accountId(), r.from(), r.to(), "PERIOD", type, r.cycleStartDay(), r.participantId());
        var position = flows.position(r.accountId(), asOf);
        Map<String, Section> sections = new LinkedHashMap<>();
        List<String> notApplicable = new ArrayList<>();
        if (r.participantId() != null) notApplicable.add("POSITION");
        if (r.categoryId() != null) {
            notApplicable.add("ECONOMIC");
            notApplicable.add("CASH");
        }
        for (String raw : r.effectiveSections()) {
            String name = raw.toUpperCase(Locale.ROOT);
            if (name.equals("ECONOMIC") || name.equals("CASH") || name.equals("POSITION")) continue;
            Section s = section(name, r);
            sections.put(name, s);
            if (!"APPLIED".equals(s.status())) notApplicable.add(name);
        }
        ForecastViews.ForecastView f = null;
        if (Boolean.TRUE.equals(r.includeForecast())) {
            f = forecast.forecast(r.accountId(), r.forecastScenario(), r.forecastHorizon(), r.forecastPeriodType(), r.forecastCycleStartDay(), asOf, null, null, null, null);
        }
        List<Warning> warnings = new ArrayList<>();
        if (economic.totalNetWorth() == null) warnings.add(new Warning("UNKNOWN_TOTAL_NET_WORTH", "Liquidez o aperturas requeridas no permiten calcular totalNetWorth.", Map.of("source", "EF-09")));
        if (r.categoryId() != null && !r.effectiveSections().contains("CATEGORIES")) warnings.add(new Warning("CATEGORY_FILTER_SECTION_NOT_REQUESTED", "El filtro de categoría requiere solicitar la sección CATEGORIES.", Map.of("categoryId", r.categoryId())));
        return new FinancialReportView(
                new FinancialReportView.Metadata(r.accountId(), r.from(), r.to(), asOf, Instant.now(), "REPEATABLE_READ", "EF-19/v1"),
                new FinancialReportView.Filters(new FinancialReportView.PeriodFilter(type.name(), r.cycleStartDay(), resolved.get(0).start(), resolved.get(resolved.size()-1).end()), r.participantId(), r.categoryId(), r.categoryScope(), r.effectiveSections(), notApplicable),
                economic, position, sections, f, warnings, f == null ? economic.completeness() : f.completeness(),
                List.of(new Source("EF-09", "FinancialFlowsUseCase: economic, cash and position bridge", "CONFIRMED"), new Source("EF-17", "ForecastUseCase, only when explicitly requested", f == null ? "NOT_REQUESTED" : "ESTIMATED")));
    }

    private Section section(String name, FinancialReportQuery r) {
        long accountId = r.accountId();
        if (name.equals("CATEGORIES")) return categories(r);
        if (name.equals("DEBTS")) {
            var d = analytics.getDebtSummary(accountId);
            return new Section("APPLIED", null, mapper.convertValue(d, new TypeReference<Map<String,Object>>() {}), List.of(), List.of());
        }
        if (name.equals("RECEIVABLES")) {
            var items = receivables.list(accountId, null, null, "name", false, 0, 100).items().stream()
                    .filter(v -> r.participantId() == null || Objects.equals(v.ownerParticipantId(), r.participantId())).toList();
            return rows("RECEIVABLES", mapper.convertValue(items, new TypeReference<List<Map<String,Object>>>() {}));
        }
        if (name.equals("FUNDS_GOALS")) return rows("FUNDS_GOALS", mapper.convertValue(funds.list(accountId, null, null, null, r.periodType() == null ? null : r.periodType().name(), r.cycleStartDay()), new TypeReference<List<Map<String,Object>>>() {}));
        if (name.equals("GOALS")) return rows("GOALS", mapper.convertValue(goals.list(accountId, null, null), new TypeReference<List<Map<String,Object>>>() {}));
        if (name.equals("ASSETS")) return rows("ASSETS", mapper.convertValue(assets.list(accountId, null, null, null), new TypeReference<List<Map<String,Object>>>() {}));
        if (name.equals("PROJECTS")) {
            var items = projects.list(accountId, null).stream().filter(v -> r.participantId() == null || Objects.equals(v.ownerParticipantId(), r.participantId())).toList();
            return rows("PROJECTS", mapper.convertValue(items, new TypeReference<List<Map<String,Object>>>() {}));
        }
        if (name.equals("CARDS")) {
            var obligations = cards.obligations(accountId, r.asOf() == null ? ctx.today() : r.asOf(), r.participantId());
            Map<String,Object> totals = mapper.convertValue(obligations, new TypeReference<Map<String,Object>>() {});
            List<Map<String,Object>> cardRows = mapper.convertValue(obligations.cards(), new TypeReference<List<Map<String,Object>>>() {});
            return new Section("APPLIED", null, totals, cardRows, List.of());
        }
        if (name.equals("BUDGETS")) {
            List<Map<String,Object>> budgetRows;
            if (r.categoryId() == null && r.participantId() == null) {
                budgetRows = jdbc.queryForList("select b.id,b.year,b.month,b.name,b.status,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? order by b.year,b.month,s.id limit ?", accountId, MAX_ROWS);
            } else if (r.categoryId() == null) {
                budgetRows = jdbc.queryForList("select b.id,b.year,b.month,b.name,b.status,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.participant_id=? order by b.year,b.month,s.id limit ?", accountId, r.participantId(), MAX_ROWS);
            } else if (r.participantId() == null) {
                budgetRows = jdbc.queryForList("with recursive category_tree(id) as (select id from categories where account_id=? and id=? union all select c.id from categories c join category_tree p on c.parent_category_id=p.id where c.account_id=?) select b.id,b.year,b.month,b.name,b.status,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.category_id in (select id from category_tree) order by b.year,b.month,s.id limit ?", accountId, r.categoryId(), accountId, accountId, MAX_ROWS);
            } else {
                budgetRows = jdbc.queryForList("with recursive category_tree(id) as (select id from categories where account_id=? and id=? union all select c.id from categories c join category_tree p on c.parent_category_id=p.id where c.account_id=?) select b.id,b.year,b.month,b.name,b.status,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.category_id in (select id from category_tree) and s.participant_id=? order by b.year,b.month,s.id limit ?", accountId, r.categoryId(), accountId, accountId, r.participantId(), MAX_ROWS);
            }
            return rows("BUDGETS", budgetRows);
        }
        String table = null;
        if (table == null) return new Section("NOT_APPLICABLE", "UNKNOWN_SECTION", Map.of(), List.of(), List.of());
        try {
            String projection = switch (name) {
                case "BUDGETS" -> "id,year,month,name,status";
                case "DEBTS" -> "id,name,total_amount,remaining_amount,state";
                default -> "id";
            };
            List<Map<String,Object>> rows = jdbc.queryForList("select " + projection + " from " + table + " where account_id=? order by 1 limit ?", accountId, MAX_ROWS);
            return rows(name, rows);
        } catch (DataAccessException ex) {
            return new Section("NOT_APPLICABLE", "SOURCE_NOT_AVAILABLE", Map.of(), List.of(), List.of(new Warning("SECTION_SOURCE_UNAVAILABLE", "La fuente no está disponible para esta sección.", Map.of("section", name))));
        }
    }

    private Section rows(String name, List<Map<String,Object>> rows) {
        return new Section("APPLIED", null, Map.of("rowCount", rows.size(), "source", name), rows, List.of());
    }

    private Section categories(FinancialReportQuery r) {
        CategoryAggregationLevel level = r.categoryScope() == null || r.categoryScope().isBlank() ? CategoryAggregationLevel.LEAF : CategoryAggregationLevel.valueOf(r.categoryScope().toUpperCase(Locale.ROOT));
        var expenses = analytics.getExpensesByCategory(new ExpenseBreakdownQuery(r.accountId(), r.from(), r.to(), r.categoryId(), null, r.participantId(), null, null, null, level));
        var incomes = analytics.getIncomesByCategory(new IncomeBreakdownQuery(r.accountId(), r.from(), r.to(), r.categoryId(), r.participantId(), null, level));
        Map<String,Object> totals = new LinkedHashMap<>(); totals.put("expenseRows", expenses.size()); totals.put("incomeRows", incomes.size()); totals.put("aggregationLevel", level.name());
        List<Map<String,Object>> rows = new ArrayList<>();
        rows.addAll(mapCategory(expenses, "EXPENSE")); rows.addAll(mapCategory(incomes, "INCOME"));
        return new Section("APPLIED", null, totals, rows, List.of());
    }

    private List<Map<String,Object>> mapCategory(List<com.easyfinance.analytics.application.response.CategoryAmountItem> items, String type) {
        return items.stream().map(i -> { Map<String,Object> m = new LinkedHashMap<>(); m.put("type", type); m.put("categoryId", i.categoryId()); m.put("categoryName", i.categoryName()); m.put("amount", i.amount()); m.put("count", i.count()); m.put("aggregationLevel", i.aggregationLevel()); return m; }).toList();
    }

    private void validate(FinancialReportQuery r) {
        if (r == null || r.accountId() == null || r.from() == null || r.to() == null || r.from().isAfter(r.to()))
            throw new BusinessRuleViolationException("REPORT_RANGE_INVALID", "accountId, from/to son obligatorios y el rango debe ser válido.");
        if (r.to().isAfter(ctx.today())) throw new BusinessRuleViolationException("REPORT_TO_IN_FUTURE", "to no puede estar en el futuro.");
        if (r.from().plusYears(10).isBefore(r.to())) throw new BusinessRuleViolationException("REPORT_RANGE_TOO_LARGE", "El rango máximo es de 10 años.");
        if (r.sections() != null && r.sections().size() > 12) throw new BusinessRuleViolationException("REPORT_SECTIONS_TOO_MANY", "Máximo 12 secciones.");
    }
}
