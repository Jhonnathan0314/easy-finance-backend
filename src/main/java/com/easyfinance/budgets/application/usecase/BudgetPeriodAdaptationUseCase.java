package com.easyfinance.budgets.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.budgets.application.port.in.BudgetPeriodAdaptationPort;
import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort;
import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort.AppliedAdaptation;
import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort.BudgetStats;
import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort.CountSum;
import com.easyfinance.budgets.application.port.out.BudgetPeriodAdaptationRepositoryPort.OutOfRangePayment;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationApplyView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationBlockerView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationConfigView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationCountSum;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationItemView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationPlanView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationRangeView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptationSummaryView;
import com.easyfinance.budgets.application.response.BudgetPeriodAdaptationResponses.AdaptedItemView;
import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner;
import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner.Action;
import com.easyfinance.budgets.domain.adaptation.BudgetAdaptationPlanner.Entry;
import com.easyfinance.budgets.domain.model.Budget;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.StoredConfig;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodType;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Explicit, confirmed adaptation of the period snapshot of the existing budgets of an account to the account's OPERATIVE resolver (COR-04B).
 * It changes ONLY period_type/period_start/period_end (+ updated_at/updated_by) of {@code budgets}: no sub-budget, impact, expense, income, payment or
 * transaction date is touched and no plan is generated. Preview is read-only; apply is one transaction under the account lock, recomputes the plan and
 * writes only when the confirmed {@code planHash} still matches (otherwise 409 or an idempotent replay).
 */
@Service
public class BudgetPeriodAdaptationUseCase implements BudgetPeriodAdaptationPort {

    public static final String BUDGET_ADAPTED = "BUDGET_PERIOD_ADAPTED";
    public static final String ADAPTATION_APPLIED = "BUDGET_PERIOD_ADAPTATION_APPLIED";
    public static final String STALE = "BUDGET_ADAPTATION_PLAN_STALE";
    public static final String BLOCKED = "BUDGET_ADAPTATION_BLOCKED";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final BudgetPeriodAdaptationRepositoryPort repository;
    private final PeriodResolutionService periodResolution;
    private final AuditEventPort audit;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.periods.application.service.PeriodModelGuard modelGuard;

    public BudgetPeriodAdaptationUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization,
                                         BudgetPeriodAdaptationRepositoryPort repository, PeriodResolutionService periodResolution, AuditEventPort audit) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.repository = repository;
        this.periodResolution = periodResolution;
        this.audit = audit;
    }

    private record Plan(Long accountId, LocalDate businessDate, List<CycleConfig> configs, List<Entry> entries, String hash) {
    }

    @Override
    @Transactional(readOnly = true)
    public AdaptationPlanView preview(Long accountId) {
        if (modelGuard != null) modelGuard.requireLegacyEntrypoint();
        CurrentUser user = user();
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        Plan plan = plan(accountId);
        List<AdaptationItemView> items = new ArrayList<>();
        int adapt = 0;
        int noChange = 0;
        int blocked = 0;
        for (Entry entry : plan.entries()) {
            Budget b = entry.budget();
            BudgetStats stats = repository.stats(accountId, b.id());
            CountSum current = repository.activeExpenses(accountId, b.periodStart(), b.periodEnd());
            CountSum target = entry.changes() ? repository.activeExpenses(accountId, entry.target().start(), entry.target().end()) : current;
            Action action = entry.action();
            switch (action) {
                case ADAPT -> adapt++;
                case NO_CHANGE -> noChange++;
                case BLOCKED -> blocked++;
            }
            items.add(new AdaptationItemView(b.id(), b.year(), b.month(), b.status().name(), b.periodType().name(), b.periodStart(), b.periodEnd(),
                    entry.target().type().name(), entry.target().start(), entry.target().end(), entry.target().transition(), action.name(),
                    entry.blockers().stream().map(x -> new AdaptationBlockerView(x.code(), x.message())).toList(),
                    stats.activeSubBudgets(), stats.plannedTotal(), stats.impactsByStatus(),
                    new AdaptationCountSum(current.count(), current.sum()), new AdaptationCountSum(target.count(), target.sum())));
        }
        List<AdaptationConfigView> configs = plan.configs().stream()
                .map(c -> new AdaptationConfigView(c.cycleStartDay(), c.effective().getYear(), c.effective().getMonthValue())).toList();
        return new AdaptationPlanView(accountId, plan.businessDate(), configs, plan.hash(), items, new AdaptationSummaryView(adapt, noChange, blocked));
    }

    @Override
    @Transactional
    public AdaptationApplyView apply(Long accountId, String planHash) {
        if (modelGuard != null) modelGuard.requireLegacyEntrypoint();
        CurrentUser user = user();
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        if (planHash == null || planHash.isBlank()) {
            throw new BusinessRuleViolationException("BUDGET_ADAPTATION_PLAN_HASH_REQUIRED", "planHash is required.");
        }
        repository.lockAccount(accountId);
        Plan plan = plan(accountId);

        if (!plan.hash().equals(planHash)) {
            AppliedAdaptation done = repository.findApplied(accountId, planHash).orElse(null);
            if (done != null) {
                return replay(done);
            }
            throw new ConflictException(STALE, "The budgets or period configuration changed since the plan was generated; request a new preview.");
        }
        List<Entry> blocked = plan.entries().stream().filter(e -> e.action() == Action.BLOCKED).toList();
        if (!blocked.isEmpty()) {
            List<Detail> details = new ArrayList<>();
            for (Entry e : blocked) {
                e.blockers().forEach(x -> details.add(new Detail("budget " + e.budget().year() + "-" + String.format("%02d", e.budget().month()) + " (id " + e.budget().id() + ")",
                        x.code() + ": " + x.message())));
            }
            throw new DetailedBusinessRuleViolationException(BLOCKED, blocked.size() + " budget(s) cannot be adapted; nothing was written.", details);
        }
        List<Entry> ordered = BudgetAdaptationPlanner.order(plan.entries()).ordered();
        if (ordered.isEmpty()) {
            return new AdaptationApplyView("NOTHING_TO_ADAPT", accountId, plan.hash(), null, 0, List.of());
        }

        List<AdaptedItemView> adapted = new ArrayList<>();
        for (Entry e : ordered) {
            Budget b = e.budget();
            repository.updatePeriod(accountId, b.id(), e.target().type(), e.target().start(), e.target().end(), user.userId());
            AdaptedItemView item = new AdaptedItemView(b.id(), b.year(), b.month(), range(b.periodType(), b.periodStart(), b.periodEnd()),
                    range(e.target().type(), e.target().start(), e.target().end()));
            adapted.add(item);
            audit.record(new AuditEvent(BUDGET_ADAPTED, "BUDGET", b.id(), accountId, user.userId(), user.participantId(),
                    metadata(plan.hash(), plan.businessDate(), b), state(item.from(), b.status().name()), state(item.to(), b.status().name())));
        }
        AppliedAdaptation saved = repository.insertApplied(accountId, plan.hash(), user.userId(), adapted.size(), summaryJson(plan.businessDate(), adapted));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("planHash", plan.hash());
        summary.put("adaptedCount", adapted.size());
        summary.put("businessDate", plan.businessDate().toString());
        audit.record(new AuditEvent(ADAPTATION_APPLIED, "BUDGET_PERIOD_ADAPTATION", saved.id(), accountId, user.userId(), user.participantId(), summary, null, null));
        return new AdaptationApplyView("APPLIED", accountId, plan.hash(), saved.appliedAt(), adapted.size(), adapted);
    }

    // ------------------------------------------------------------------------------------------------ plan

    private Plan plan(Long accountId) {
        LocalDate today = periodResolution.businessDate();
        List<StoredConfig> stored = periodResolution.storedConfigs(accountId);
        List<CycleConfig> configs = PeriodResolutionService.toConfigs(stored);
        var resolver = periodResolution.operative(accountId);
        List<Entry> entries = BudgetAdaptationPlanner.evaluate(repository.findBudgets(accountId), resolver, today);
        for (Entry entry : entries) {
            if (entry.changes()) {
                impactRules(accountId, entry);
            }
        }
        BudgetAdaptationPlanner.checkOverlaps(entries);
        BudgetAdaptationPlanner.checkOrder(entries);
        String hash = BudgetAdaptationPlanner.hash(accountId, BudgetAdaptationPlanner.configRefs(configs), entries);
        return new Plan(accountId, today, configs, entries, hash);
    }

    /**
     * A budget whose range changes cannot have ACTIVE (pending installment) impacts, whose due date could change of period, nor PAID impacts whose debt
     * payments (or the expenses generated from them) are dated inside the current range but outside the target range. CANCELLED impacts are ignored.
     * Note: impact.expense_id is the ORIGIN expense of the debt (its date is the purchase date), so it is not a range criterion.
     */
    private void impactRules(Long accountId, Entry entry) {
        Budget b = entry.budget();
        BudgetStats stats = repository.stats(accountId, b.id());
        int active = stats.impactsByStatus().getOrDefault("ACTIVE", 0);
        if (active > 0) {
            entry.block(BudgetAdaptationPlanner.IMPACT_PENDING, "The budget has " + active + " ACTIVE (pending) installment impact(s); their due dates could change of period.");
        }
        if (stats.impactsByStatus().getOrDefault("PAID", 0) > 0) {
            List<OutOfRangePayment> out = repository.paidImpactDatesOutsideTarget(accountId, b.id(), b.periodStart(), b.periodEnd(), entry.target().start(), entry.target().end());
            for (OutOfRangePayment p : out) {
                entry.block(BudgetAdaptationPlanner.IMPACT_OUT_OF_RANGE, "PAID impact of debt " + p.debtId() + " is linked to payment " + p.paymentId() + " dated "
                        + p.date() + ", outside the target range " + entry.target().start() + ".." + entry.target().end() + ".");
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ replay / json

    private static AdaptationRangeView range(PeriodType type, LocalDate start, LocalDate end) {
        return new AdaptationRangeView(type.name(), start, end);
    }

    private static Map<String, Object> metadata(String hash, LocalDate today, Budget b) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("planHash", hash);
        map.put("businessDate", today.toString());
        map.put("year", b.year());
        map.put("month", b.month());
        return map;
    }

    private static Map<String, Object> state(AdaptationRangeView r, String status) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("periodType", r.type());
        map.put("periodStart", r.start().toString());
        map.put("periodEnd", r.end().toString());
        map.put("status", status);
        return map;
    }

    private static String summaryJson(LocalDate businessDate, List<AdaptedItemView> adapted) {
        ObjectNode root = JSON.createObjectNode();
        root.put("businessDate", businessDate.toString());
        ArrayNode array = root.putArray("adapted");
        for (AdaptedItemView a : adapted) {
            ObjectNode n = array.addObject();
            n.put("budgetId", a.budgetId());
            n.put("year", a.year());
            n.put("month", a.month());
            n.set("from", rangeNode(a.from()));
            n.set("to", rangeNode(a.to()));
        }
        return root.toString();
    }

    private static ObjectNode rangeNode(AdaptationRangeView r) {
        ObjectNode n = JSON.createObjectNode();
        n.put("type", r.type());
        n.put("start", r.start().toString());
        n.put("end", r.end().toString());
        return n;
    }

    private static AdaptationRangeView rangeOf(JsonNode n) {
        return new AdaptationRangeView(n.get("type").asText(), LocalDate.parse(n.get("start").asText()), LocalDate.parse(n.get("end").asText()));
    }

    private AdaptationApplyView replay(AppliedAdaptation done) {
        List<AdaptedItemView> adapted = new ArrayList<>();
        try {
            for (JsonNode n : JSON.readTree(done.summaryJson()).get("adapted")) {
                adapted.add(new AdaptedItemView(n.get("budgetId").asLong(), n.get("year").asInt(), n.get("month").asInt(), rangeOf(n.get("from")), rangeOf(n.get("to"))));
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Stored adaptation summary is not readable.", ex);
        }
        return new AdaptationApplyView("ALREADY_APPLIED", done.accountId(), done.planHash(), done.appliedAt(), done.itemsCount(), adapted);
    }

    private CurrentUser user() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }
}
