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
import com.easyfinance.analytics.application.query.CashflowGroupBy;
import com.easyfinance.analytics.application.query.DebtAnalyticsQuery;
import com.easyfinance.analytics.application.query.DebtAnalyticsState;
import com.easyfinance.assets.application.usecase.AssetUseCase;
import com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort;
import com.easyfinance.budgets.domain.model.CategoryBudgetScope;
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
    private final BudgetExpenseExecutionQueryPort budgetExecution;

    public FinancialReportQueryUseCase(FinancialFlowsUseCase flows, ForecastUseCase forecast, LiquidityContext ctx,
                                       PeriodResolutionService periods, JdbcTemplate jdbc, AnalyticsQueryPort analytics,
                                       FundQueryUseCase funds, SavingsGoalUseCase goals, ReceivableUseCase receivables,
                                       AssetUseCase assets, ProjectUseCase projects, CardObligationsPort cards, ObjectMapper mapper,
                                       BudgetExpenseExecutionQueryPort budgetExecution) {
        this.flows = flows; this.forecast = forecast; this.ctx = ctx; this.periods = periods; this.jdbc = jdbc;
        this.analytics = analytics; this.funds = funds; this.goals = goals; this.receivables = receivables; this.assets = assets; this.projects = projects; this.cards = cards; this.mapper = mapper;
        this.budgetExecution = budgetExecution;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FinancialReportView query(FinancialReportQuery r) {
        validate(r);
        ctx.reader(r.accountId());
        validateFilters(r);
        LocalDate asOf = r.asOf() == null ? ctx.today() : r.asOf();
        PeriodType type = r.periodType() == null ? PeriodType.CALENDAR_MONTH : r.periodType();
        var resolved = periods.resolver(r.accountId(), type, r.cycleStartDay()).covering(r.from(), r.to());
        var economic = flows.flows(r.accountId(), r.from(), r.to(), "PERIOD", type, r.cycleStartDay(), r.participantId());
        var position = flows.position(r.accountId(), asOf);
        Map<String, Section> sections = new LinkedHashMap<>();
        Set<String> notApplicable = new LinkedHashSet<>();
        addNotApplicableFilters(r, notApplicable);
        for (String raw : r.effectiveSections()) {
            String name = raw.toUpperCase(Locale.ROOT);
            if (name.equals("ECONOMIC") || name.equals("CASH") || name.equals("POSITION")) continue;
            Section s = section(name, r, resolved);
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
        String completeness = globalCompleteness(economic.completeness(), sections, f, warnings);
        return new FinancialReportView(
                new FinancialReportView.Metadata(r.accountId(), r.from(), r.to(), asOf, Instant.now(), "REPEATABLE_READ", "EF-19/v1"),
                new FinancialReportView.Filters(new FinancialReportView.PeriodFilter(type.name(), r.cycleStartDay(), resolved.get(0).start(), resolved.get(resolved.size()-1).end()), r.participantId(), r.categoryId(), r.categoryScope(), r.effectiveSections(), List.copyOf(notApplicable)),
                economic, position, sections, f, warnings, completeness,
                List.of(new Source("EF-09", "FinancialFlowsUseCase: economic, cash and position bridge", "CONFIRMED"), new Source("EF-17", "ForecastUseCase, only when explicitly requested", f == null ? "NOT_REQUESTED" : "ESTIMATED")));
    }

    private Section section(String name, FinancialReportQuery r, List<com.easyfinance.periods.domain.ResolvedPeriod> resolved) {
        long accountId = r.accountId();
        if (name.equals("CATEGORIES")) return categories(r);
        if (name.equals("DEBTS")) {
            Object d = r.participantId() == null && r.categoryId() == null
                    ? analytics.getDebtSummary(accountId)
                    : analytics.getDebtAnalytics(new DebtAnalyticsQuery(accountId, r.from(), r.to(), CashflowGroupBy.MONTH, DebtAnalyticsState.ACTIVE, r.participantId(), r.categoryId(), null));
            return new Section("APPLIED", null, mapper.convertValue(d, new TypeReference<Map<String,Object>>() {}), List.of(), List.of());
        }
        if (name.equals("RECEIVABLES")) {
            var items = receivableRows(accountId, r.participantId());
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
                budgetRows = jdbc.queryForList("select b.id,b.year,b.month,b.name,b.status,b.period_type,b.period_start,b.period_end,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? order by b.year,b.month,s.id", accountId);
            } else if (r.categoryId() == null) {
                budgetRows = jdbc.queryForList("select b.id,b.year,b.month,b.name,b.status,b.period_type,b.period_start,b.period_end,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.participant_id=? order by b.year,b.month,s.id", accountId, r.participantId());
            } else if (r.participantId() == null) {
                budgetRows = jdbc.queryForList("with recursive category_tree(id) as (select id from categories where account_id=? and id=? union all select c.id from categories c join category_tree p on c.parent_category_id=p.id where c.account_id=?) select b.id,b.year,b.month,b.name,b.status,b.period_type,b.period_start,b.period_end,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.category_id in (select id from category_tree) order by b.year,b.month,s.id", accountId, r.categoryId(), accountId, accountId);
            } else {
                budgetRows = jdbc.queryForList("with recursive category_tree(id) as (select id from categories where account_id=? and id=? union all select c.id from categories c join category_tree p on c.parent_category_id=p.id where c.account_id=?) select b.id,b.year,b.month,b.name,b.status,b.period_type,b.period_start,b.period_end,s.id as sub_budget_id,s.category_id,s.participant_id,s.planned_amount,s.category_scope from budgets b join sub_budgets s on s.budget_id=b.id where b.account_id=? and s.category_id in (select id from category_tree) and s.participant_id=? order by b.year,b.month,s.id", accountId, r.categoryId(), accountId, accountId, r.participantId());
            }
            return budgetRows(r, resolved, budgetRows);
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
        if (rows.size() > MAX_ROWS) throw new BusinessRuleViolationException("REPORT_SECTION_TOO_LARGE", "La sección " + name + " supera el límite de " + MAX_ROWS + " filas.");
        return new Section("APPLIED", null, Map.of("rowCount", rows.size(), "source", name), rows, List.of());
    }

    private List<com.easyfinance.receivables.application.response.ReceivableResponses.ReceivableView> receivableRows(long accountId, Long participantId) {
        var first = receivables.list(accountId, null, null, "name", false, 0, 100);
        if (first.totalElements() > MAX_ROWS) throw new BusinessRuleViolationException("REPORT_SECTION_TOO_LARGE", "RECEIVABLES supera el límite de " + MAX_ROWS + " filas.");
        List<com.easyfinance.receivables.application.response.ReceivableResponses.ReceivableView> all = new ArrayList<>(first.items());
        for (int page = 1; page < first.totalPages(); page++) all.addAll(receivables.list(accountId, null, null, "name", false, page, 100).items());
        return all.stream().filter(v -> participantId == null || Objects.equals(v.ownerParticipantId(), participantId)).toList();
    }

    private Section budgetRows(FinancialReportQuery r, List<com.easyfinance.periods.domain.ResolvedPeriod> resolved, List<Map<String,Object>> raw) {
        if (raw.size() > MAX_ROWS) throw new BusinessRuleViolationException("REPORT_SECTION_TOO_LARGE", "BUDGETS supera el límite de " + MAX_ROWS + " filas.");
        Set<String> labels = resolved.stream().map(p -> p.label().toString()).collect(java.util.stream.Collectors.toSet());
        List<Map<String,Object>> filtered = raw.stream().filter(row -> labels.isEmpty() || labels.contains(row.get("year") + "-" + String.format("%02d", row.get("month")))).map(row -> (Map<String,Object>) new LinkedHashMap<>(row)).toList();
        Map<ExecutionKey, java.math.BigDecimal> executions = new HashMap<>();
        List<Map<String,Object>> output = filtered.stream().<Map<String,Object>>map(row -> {
            Map<String,Object> out = new LinkedHashMap<>(row); Long category = ((Number) row.get("category_id")).longValue();
            var period = budgetPeriod(row, resolved, r.from(), r.to());
            Long participant = row.get("participant_id") == null ? null : ((Number) row.get("participant_id")).longValue();
            ExecutionKey key = new ExecutionKey(period.start(), period.end(), category, participant, scope(row.get("category_scope")));
            java.math.BigDecimal executed = executions.computeIfAbsent(key, k -> executionFor(r.accountId(), k));
            java.math.BigDecimal planned = new java.math.BigDecimal(row.get("planned_amount").toString()); out.put("executed_amount", executed); out.put("pending_amount", planned.subtract(executed).max(java.math.BigDecimal.ZERO)); return out;
        }).toList();
        java.math.BigDecimal planned = output.stream().map(x -> new java.math.BigDecimal(x.get("planned_amount").toString())).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
        java.math.BigDecimal executed = output.stream().map(x -> new java.math.BigDecimal(x.get("executed_amount").toString())).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
        java.math.BigDecimal pending = output.stream().map(x -> new java.math.BigDecimal(x.get("pending_amount").toString())).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
        return new Section("APPLIED", null, Map.of("rowCount", output.size(), "plannedAmount", planned, "executedAmount", executed, "pendingAmount", pending, "periodType", r.periodType() == null ? PeriodType.CALENDAR_MONTH.name() : r.periodType().name()), output, List.of());
    }

    private java.math.BigDecimal executionFor(long accountId, ExecutionKey key) {
        if (key.participantId() == null) {
            return budgetExecution.sumManualExecutionByCategoryScope(accountId, key.from(), key.to(), List.of(new BudgetExpenseExecutionQueryPort.CategoryScopeKey(key.categoryId(), key.scope()))).getOrDefault(key.categoryId(), java.math.BigDecimal.ZERO);
        }
        return budgetExecution.sumManualExecutionByCategoryParticipantScope(accountId, key.from(), key.to(), List.of(new BudgetExpenseExecutionQueryPort.CategoryParticipantScopeKey(key.categoryId(), key.participantId(), key.scope()))).getOrDefault(new BudgetExpenseExecutionQueryPort.CategoryParticipantKey(key.categoryId(), key.participantId()), java.math.BigDecimal.ZERO);
    }

    private com.easyfinance.periods.domain.ResolvedPeriod budgetPeriod(Map<String,Object> row, List<com.easyfinance.periods.domain.ResolvedPeriod> resolved, LocalDate fallbackFrom, LocalDate fallbackTo) {
        LocalDate start = dateValue(row.get("period_start"));
        LocalDate end = dateValue(row.get("period_end"));
        if (start != null && end != null) return new com.easyfinance.periods.domain.ResolvedPeriod(java.time.YearMonth.from(end), start, end, PeriodType.CALENDAR_MONTH, false);
        String label = row.get("year") + "-" + String.format("%02d", row.get("month"));
        return resolved.stream().filter(p -> p.label().toString().equals(label)).findFirst().orElse(new com.easyfinance.periods.domain.ResolvedPeriod(java.time.YearMonth.from(fallbackTo), fallbackFrom, fallbackTo, PeriodType.CALENDAR_MONTH, false));
    }

    private LocalDate dateValue(Object value) { return value instanceof LocalDate d ? d : value == null ? null : LocalDate.parse(value.toString()); }

    private record ExecutionKey(LocalDate from, LocalDate to, Long categoryId, Long participantId, CategoryBudgetScope scope) {}

    private CategoryBudgetScope scope(Object value) { return value == null ? CategoryBudgetScope.EXACT : CategoryBudgetScope.valueOf(value.toString().toUpperCase(Locale.ROOT)); }

    private void addNotApplicableFilters(FinancialReportQuery r, Set<String> notApplicable) {
        Set<String> requested = r.effectiveSections().stream().map(s -> s.toUpperCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
        if (r.participantId() != null) requested.stream()
                .filter(s -> !Set.of("ECONOMIC", "CASH", "CATEGORIES", "DEBTS", "RECEIVABLES", "PROJECTS", "CARDS", "BUDGETS").contains(s))
                .forEach(notApplicable::add);
        if (r.categoryId() != null) requested.stream()
                .filter(s -> !Set.of("CATEGORIES", "DEBTS", "BUDGETS").contains(s))
                .forEach(notApplicable::add);
        if ((r.participantId() != null || r.categoryId() != null) && Boolean.TRUE.equals(r.includeForecast())) notApplicable.add("FORECAST");
    }

    private String globalCompleteness(String economic, Map<String,Section> sections, ForecastViews.ForecastView forecast, List<Warning> warnings) {
        if (!"COMPLETE".equals(economic) || sections.values().stream().anyMatch(s -> !"APPLIED".equals(s.status())) || sections.values().stream().anyMatch(s -> !s.warnings().isEmpty()) || (forecast != null && !"COMPLETE".equals(forecast.completeness()))) return "PARTIAL";
        return "COMPLETE";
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
        if (r.categoryScope() != null && !r.categoryScope().isBlank()) {
            try { CategoryAggregationLevel.valueOf(r.categoryScope().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ex) { throw new BusinessRuleViolationException("REPORT_CATEGORY_SCOPE_INVALID", "categoryScope debe ser LEAF, ROOT o TREE."); }
        }
    }

    private void validateFilters(FinancialReportQuery r) {
        if (r.participantId() != null && jdbc.queryForObject("select count(*) from account_participants where account_id=? and participant_id=? and status='ACTIVE'", Integer.class, r.accountId(), r.participantId()) == 0)
            throw new BusinessRuleViolationException("REPORT_PARTICIPANT_INVALID", "participantId debe pertenecer a la cuenta y estar activo.");
        if (r.categoryId() != null && jdbc.queryForObject("select count(*) from categories where account_id=? and id=? and status='ACTIVE' and type in ('EXPENSE','INCOME')", Integer.class, r.accountId(), r.categoryId()) == 0)
            throw new BusinessRuleViolationException("REPORT_CATEGORY_INVALID", "categoryId debe pertenecer a la cuenta y ser una categoría financiera activa.");
    }
}
