package com.easyfinance.periods.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.periods.application.command.PeriodCommands.ApplyUniformCycle;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.StoredConfig;
import com.easyfinance.periods.application.port.out.UniformCycleRepositoryPort;
import com.easyfinance.periods.application.response.PeriodResponses.BudgetWindowChange;
import com.easyfinance.periods.application.response.PeriodResponses.ExecutionByLabel;
import com.easyfinance.periods.application.response.PeriodResponses.ImpactMoveView;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodConfigView;
import com.easyfinance.periods.application.response.PeriodResponses.UniformBlocker;
import com.easyfinance.periods.application.response.PeriodResponses.UniformPreviewView;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.periods.domain.UniformCyclePlanner;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetChange;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.BudgetToCreate;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactMove;
import com.easyfinance.periods.domain.UniformCyclePlanner.ImpactRow;
import com.easyfinance.periods.domain.UniformCyclePlanner.Plan;
import com.easyfinance.receivables.application.service.IdempotencyService;
import com.easyfinance.receivables.domain.IdempotentOperation;
import com.easyfinance.receivables.domain.ResourceType;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.RequestHash;
import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.ConflictException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException;
import com.easyfinance.shared.domain.DetailedBusinessRuleViolationException.Detail;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * CICLOS-01 F2 — {@code applyUniform(account, day)}: ONE start day for the whole history of the account, kept as a single retroactive validity.
 * Everything that is persisted per period (budget snapshot, installment impacts and their derived sub-budgets, validities) is rebuilt in ONE transaction
 * from immutable data; everything else (expenses, incomes, payments, manual plans, explicit income assignments) is only read through date ranges and never written.
 * The result is a function of the day only (idempotent, reversible by applying the previous day, independent of the path).
 */
@Service
public class PeriodUniformCycleUseCase implements UniformCyclePort {

    public static final String APPLIED = "ACCOUNT_PERIOD_CONFIG_APPLIED";
    private static final String AGGREGATE = "ACCOUNT_PERIOD_CONFIG";
    private static final String LOCK_TIMEOUT = "5s";

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final UniformCycleRepositoryPort repository;
    private final PeriodConfigRepositoryPort configRepository;
    private final PeriodConfigPort configPort;
    private final BusinessClock clock;
    private final AuditEventPort audit;
    private final IdempotencyService idempotency;
    private final com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort executionQuery;
    private final com.easyfinance.periods.application.service.UniformApplyGate applyGate;

    public PeriodUniformCycleUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization, UniformCycleRepositoryPort repository,
                                     PeriodConfigRepositoryPort configRepository, PeriodConfigPort configPort, BusinessClock clock, AuditEventPort audit,
                                     IdempotencyService idempotency, com.easyfinance.budgets.application.port.out.BudgetExpenseExecutionQueryPort executionQuery,
                                     com.easyfinance.periods.application.service.UniformApplyGate applyGate) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.repository = repository;
        this.configRepository = configRepository;
        this.configPort = configPort;
        this.clock = clock;
        this.audit = audit;
        this.idempotency = idempotency;
        this.executionQuery = executionQuery;
        this.applyGate = applyGate;
    }

    /** Everything a plan was computed from; its hash is the {@code previewHash}. */
    private record Snapshot(List<BudgetRow> budgets, List<ImpactRow> impacts, List<StoredConfig> stored, Plan plan, String hash, UniformCycleRepositoryPort.CycleDependentData cycleData) {
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UniformPreviewView preview(Long accountId, Integer cycleStartDay) {
        CurrentUser user = user();
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        int day = requireDay(cycleStartDay);
        Snapshot snapshot = snapshot(accountId, day);
        return toPreview(accountId, day, snapshot);
    }

    @Override
    @Transactional
    public PeriodConfigView apply(ApplyUniformCycle command) {
        CurrentUser user = user();
        Long accountId = command.accountId();
        authorization.requireActiveAdminForActiveAccount(accountId, user.participantId());
        applyGate.requireEnabled(); // R1: before the day check, any lock, the idempotency claim or any write
        int day = requireDay(command.cycleStartDay());
        if (command.previewHash() == null || command.previewHash().isBlank()) {
            throw new BusinessRuleViolationException("PERIOD_PREVIEW_HASH_REQUIRED", "previewHash is required: request the preview of the day first.");
        }
        repository.setLockTimeout(LOCK_TIMEOUT);
        repository.lockForUniform(accountId);
        IdempotencyService.Claim claim = idempotency.claim(accountId, IdempotentOperation.APPLY_PERIOD_CONFIG, RequestIdempotencyContext.key(),
                RequestHash.of(Map.of("accountId", accountId, "day", day, "previewHash", command.previewHash())), user.userId());
        if (claim.replay()) {
            return configPort.get(accountId);
        }

        Snapshot snapshot = snapshot(accountId, day);
        if (!snapshot.hash().equals(command.previewHash())) {
            throw new ConflictException("PERIOD_PREVIEW_STALE", "The account changed since the preview was computed; request a fresh preview.");
        }
        Plan plan = snapshot.plan();
        if (!plan.blockers().isEmpty()) {
            throw new DetailedBusinessRuleViolationException("PERIOD_UNIFORM_BLOCKED", "The uniform cycle cannot be applied.",
                    plan.blockers().stream().map(b -> new Detail(b.code(), b.message())).toList());
        }
        if (plan.isEmpty() && isUniformAt(snapshot.stored(), day)) {
            idempotency.complete(claim, ResourceType.PERIOD_CONFIG, snapshot.stored().getFirst().id());
            return configPort.get(accountId); // already in this state: nothing to write, nothing to audit
        }

        Map<String, String> originBefore = repository.originFingerprint(accountId);
        Long actor = user.userId();
        // (3) snapshot of the budgets: later-moving first (descending label), then the rest (ascending), so the non-deferrable overlap trigger never sees an overlap
        for (BudgetChange change : plan.budgetChanges()) {
            repository.updateBudgetWindow(accountId, change.before().id(), change.target().type(), change.target().start(), change.target().end(), actor);
        }
        // (4) missing destination budgets, created empty with the window of their label
        for (BudgetToCreate create : plan.budgetsToCreate()) {
            repository.createBudget(accountId, create.target(), actor);
        }
        Map<YearMonth, Long> budgetIds = repository.budgetIdsByLabel(accountId);
        // (5) re-anchor every installment impact and its derived sub-budget (forward moves first, by descending label; then the rest)
        for (ImpactMove move : plan.impactMoves()) {
            repository.moveImpact(accountId, move.before().id(), move.before().subBudgetId(), budgetIds.get(move.to()), move.to());
        }
        // (9) D-G: future unconfirmed occurrences of CYCLE recurrences and budget alerts keyed by an obsolete window were materialised with the old windows: the normal refresh regenerates them
        UniformCycleRepositoryPort.CycleDependentData regenerated = repository.regenerateCycleDependentData(accountId, clock.today());
        // (6) one retroactive validity replaces the previous ones (archived in the audit event below)
        Long configId = repository.replaceValidities(accountId, day, actor);
        // (8) postconditions inside the transaction: any violation is an exception, hence a total rollback
        verifyPostconditions(accountId, day, snapshot, originBefore);
        if (regenerated.occurrences() != snapshot.cycleData().occurrences() || regenerated.staleBudgetAlerts() != snapshot.cycleData().staleBudgetAlerts()) {
            throw new IllegalStateException("PERIOD_UNIFORM_POSTCONDITION_FAILED: cycle-dependent data differs from the preview");
        }
        // (7) audit in the same transaction
        audit.record(new AuditEvent(APPLIED, AGGREGATE, configId, accountId, actor, user.participantId(), metadata(day, snapshot, budgetIds, regenerated, repository.rowCounts(accountId)),
                previousState(snapshot), newState(configId, day)));
        idempotency.complete(claim, ResourceType.PERIOD_CONFIG, configId);
        return configPort.get(accountId);
    }

    // ------------------------------------------------------------------------------------------------------------------------------------------------

    private Snapshot snapshot(Long accountId, int day) {
        List<BudgetRow> budgets = repository.budgets(accountId);
        List<ImpactRow> impacts = repository.impacts(accountId);
        List<StoredConfig> stored = configRepository.findByAccount(accountId);
        Plan plan = UniformCyclePlanner.plan(day, budgets, impacts);
        // the hash covers what the plan depends on AND what the preview shows or the operation must not change: derived plan placement, manual plans, expenses, incomes (with their
        // explicit assignments), debt payments and the cycle-dependent recurrence data
        Map<String, String> extras = new LinkedHashMap<>(repository.originFingerprint(accountId));
        extras.put("derivedPlacement", repository.derivedPlacementFingerprint(accountId));
        UniformCycleRepositoryPort.CycleDependentData cycleData = repository.cycleDependentData(accountId, clock.today(), plan.budgetChanges().stream().map(c -> c.before().id()).toList());
        extras.put("cycleData", cycleData.occurrences() + "/" + cycleData.staleBudgetAlerts() + "/" + cycleData.fingerprint());
        String hash = UniformCyclePlanner.hash(day, budgets, impacts, PeriodResolutionService.toConfigs(stored), extras);
        return new Snapshot(budgets, impacts, stored, plan, hash, cycleData);
    }

    private UniformPreviewView toPreview(Long accountId, int day, Snapshot snapshot) {
        Plan plan = snapshot.plan();
        Map<Long, BudgetRow> budgetById = new HashMap<>();
        Map<YearMonth, BudgetRow> budgetByLabel = new HashMap<>();
        snapshot.budgets().forEach(b -> {
            budgetById.put(b.id(), b);
            budgetByLabel.put(b.label(), b);
        });
        List<BudgetWindowChange> budgetChanges = new ArrayList<>();
        List<ExecutionByLabel> execution = new ArrayList<>();
        Map<Long, List<Long>> categories = repository.manualPlanCategories(accountId);
        for (BudgetChange c : plan.budgetChanges().stream().sorted(java.util.Comparator.comparing(x -> x.before().label())).toList()) {
            BudgetRow b = c.before();
            ResolvedPeriod t = c.target();
            budgetChanges.add(new BudgetWindowChange(b.id(), b.year(), b.month(), b.periodType(), b.start(), b.end(), t.type().name(), t.start(), t.end()));
            execution.add(new ExecutionByLabel(b.year(), b.month(), manualExecution(accountId, categories.get(b.id()), b.start(), b.end()), manualExecution(accountId, categories.get(b.id()), t.start(), t.end())));
        }
        int normalized = 0;
        List<ImpactMoveView> moves = new ArrayList<>();
        for (ImpactMove m : plan.impactMoves().stream().sorted(java.util.Comparator.comparing((ImpactMove x) -> x.before().debtId()).thenComparing(x -> x.before().label())).toList()) {
            BudgetRow current = budgetById.get(m.before().budgetId());
            boolean coherent = current != null && !m.installmentDate().isBefore(current.start()) && !m.installmentDate().isAfter(current.end());
            if (!coherent) {
                normalized++;
            }
            moves.add(new ImpactMoveView(m.before().id(), m.before().debtId(), m.before().status(), m.before().year(), m.before().month(), m.before().budgetId(),
                    m.to().getYear(), m.to().getMonthValue(), budgetByLabel.containsKey(m.to()), m.installmentDate(), coherent ? "REANCHORED" : "COHERENCE"));
        }
        PeriodResolver operative = PeriodResolver.operative(PeriodResolutionService.toConfigs(snapshot.stored()));
        boolean uniform = isUniform(snapshot.stored());
        LocalDate today = clock.today();
        Integer currentDay = operative.startDay(operative.labelOf(today));
        List<UniformBlocker> blockers = plan.blockers().stream().map(b -> new UniformBlocker(b.code(), b.message())).toList();
        return new UniformPreviewView(accountId, currentDay, uniform, day, plan.isEmpty() && isUniformAt(snapshot.stored(), day), budgetChanges, moves, normalized,
                plan.budgetsToCreate().stream().map(c -> c.target().label().toString()).toList(), execution, repository.explicitIncomeAssignments(accountId), snapshot.cycleData().occurrences(),
                snapshot.cycleData().staleBudgetAlerts(), blockers, snapshot.hash(), applyGate.enabled());
    }

    private static boolean isUniform(List<StoredConfig> stored) {
        return stored.size() == 1 && stored.getFirst().effectiveYear() == UniformCyclePlanner.RETROACTIVE_FROM.getYear()
                && stored.getFirst().effectiveMonth() == UniformCyclePlanner.RETROACTIVE_FROM.getMonthValue();
    }

    private static boolean isUniformAt(List<StoredConfig> stored, int day) {
        return isUniform(stored) && stored.getFirst().cycleStartDay() == day;
    }

    private void verifyPostconditions(Long accountId, int day, Snapshot before, Map<String, String> originBefore) {
        List<String> violations = new ArrayList<>();
        PeriodResolver stored = PeriodResolver.operative(PeriodResolutionService.toConfigs(configRepository.findByAccount(accountId)));
        List<BudgetRow> budgets = repository.budgets(accountId);
        Map<YearMonth, BudgetRow> byLabel = new HashMap<>();
        Map<Long, BudgetRow> byId = new HashMap<>();
        for (BudgetRow b : budgets) {
            byLabel.put(b.label(), b);
            byId.put(b.id(), b);
            ResolvedPeriod expected = stored.resolve(b.label());
            if (!expected.type().name().equals(b.periodType()) || !expected.sameRange(b.start(), b.end())) {
                violations.add("budget " + b.label() + " does not match the window of its label");
            }
        }
        List<BudgetRow> ordered = budgets.stream().sorted(java.util.Comparator.comparing(BudgetRow::start)).toList();
        for (int i = 1; i < ordered.size(); i++) {
            if (!ordered.get(i).start().isAfter(ordered.get(i - 1).end())) {
                violations.add("budgets " + ordered.get(i - 1).label() + " and " + ordered.get(i).label() + " overlap");
            }
        }
        Map<Long, Long> derived = repository.derivedSubBudgetBudget(accountId);
        Map<Long, List<ImpactRow>> byDebt = new TreeMap<>();
        List<ImpactRow> impacts = repository.impacts(accountId);
        impacts.forEach(i -> byDebt.computeIfAbsent(i.debtId(), k -> new ArrayList<>()).add(i));
        if (impacts.size() != before.impacts().size()) {
            violations.add("the number of impacts changed");
        }
        for (List<ImpactRow> debtImpacts : byDebt.values()) {
            debtImpacts.sort(java.util.Comparator.comparing(ImpactRow::label));
            for (int n = 0; n < debtImpacts.size(); n++) {
                ImpactRow i = debtImpacts.get(n);
                BudgetRow budget = byId.get(i.budgetId());
                LocalDate date = i.debtStartDate().plusMonths(n);
                if (budget == null || !budget.label().equals(i.label())) {
                    violations.add("impact " + i.id() + " is not in the budget of its label " + i.label());
                } else if (date.isBefore(budget.start()) || date.isAfter(budget.end())) {
                    violations.add("installment " + date + " of impact " + i.id() + " is outside its budget window");
                }
                if (!stored.labelOf(date).equals(i.label())) {
                    violations.add("impact " + i.id() + " label " + i.label() + " is not the label of " + date);
                }
                if (!java.util.Objects.equals(derived.get(i.id()), i.budgetId())) {
                    violations.add("derived sub-budget of impact " + i.id() + " is not in the budget of the impact");
                }
            }
        }
        Map<String, String> originAfter = repository.originFingerprint(accountId);
        if (!originAfter.equals(originBefore)) {
            violations.add("source data changed: " + originAfter.entrySet().stream().filter(e -> !e.getValue().equals(originBefore.get(e.getKey()))).map(Map.Entry::getKey).toList());
        }
        if (!isUniformAt(configRepository.findByAccount(accountId), day)) {
            violations.add("stored validity does not resolve to day " + day);
        }
        if (!violations.isEmpty()) {
            throw new IllegalStateException("PERIOD_UNIFORM_POSTCONDITION_FAILED: " + String.join("; ", violations.stream().limit(10).toList()));
        }
    }

    private Map<String, Object> metadata(int day, Snapshot snapshot, Map<YearMonth, Long> budgetIds, UniformCycleRepositoryPort.CycleDependentData regenerated, Map<String, Long> postCounts) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("previousCycleStartDay", previousDay(snapshot.stored()));
        map.put("cycleStartDay", day);
        map.put("previewHash", snapshot.hash());
        map.put("budgetsUpdated", snapshot.plan().budgetChanges().size());
        map.put("budgetsCreated", snapshot.plan().budgetsToCreate().size());
        map.put("cycleOccurrencesRemoved", regenerated.occurrences());
        map.put("postCounts", postCounts);
        map.put("staleBudgetAlertsRemoved", regenerated.staleBudgetAlerts());
        map.put("impactsMoved", snapshot.plan().impactMoves().size());
        List<Map<String, Object>> budgets = new ArrayList<>();
        for (BudgetChange c : snapshot.plan().budgetChanges()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("budgetId", c.before().id());
            m.put("fromType", c.before().periodType());
            m.put("fromStart", c.before().start().toString());
            m.put("fromEnd", c.before().end().toString());
            m.put("toType", c.target().type().name());
            m.put("toStart", c.target().start().toString());
            m.put("toEnd", c.target().end().toString());
            budgets.add(m);
        }
        map.put("budgets", budgets);
        map.put("createdBudgetIds", snapshot.plan().budgetsToCreate().stream().map(c -> budgetIds.get(c.target().label())).toList());
        List<Map<String, Object>> moves = new ArrayList<>();
        for (ImpactMove mv : snapshot.plan().impactMoves()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("impactId", mv.before().id());
            m.put("fromBudgetId", mv.before().budgetId());
            m.put("fromLabel", mv.before().label().toString());
            m.put("toBudgetId", budgetIds.get(mv.to()));
            m.put("toLabel", mv.to().toString());
            moves.add(m);
        }
        map.put("impacts", moves);
        return map;
    }

    private static Integer previousDay(List<StoredConfig> stored) {
        return stored.isEmpty() ? null : stored.getLast().cycleStartDay();
    }

    private static Map<String, Object> previousState(Snapshot snapshot) {
        Map<String, Object> map = new LinkedHashMap<>();
        List<Map<String, Object>> validities = new ArrayList<>();
        for (StoredConfig s : snapshot.stored()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("configId", s.id());
            v.put("cycleStartDay", s.cycleStartDay());
            v.put("effectiveYear", s.effectiveYear());
            v.put("effectiveMonth", s.effectiveMonth());
            validities.add(v);
        }
        map.put("validities", validities);
        return map;
    }

    private static Map<String, Object> newState(Long configId, int day) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("configId", configId);
        map.put("cycleStartDay", day);
        map.put("effectiveYear", UniformCyclePlanner.RETROACTIVE_FROM.getYear());
        map.put("effectiveMonth", UniformCyclePlanner.RETROACTIVE_FROM.getMonthValue());
        return map;
    }

    private static int requireDay(Integer day) {
        if (day == null) {
            throw new BusinessRuleViolationException("PERIOD_CONFIG_INVALID_DAY", "Cycle start day must be between 1 and 28.");
        }
        return CycleConfig.requireDay(day);
    }

    private CurrentUser user() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }

    /** Manual execution of a window with the SAME rule the budget module uses (SIMPLE manual/import expenses, active, by the categories of the budget's manual plans). */
    private BigDecimal manualExecution(Long accountId, List<Long> categoryIds, LocalDate from, LocalDate to) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return BigDecimal.ZERO;
        }
        return executionQuery.sumManualExecutionByCategory(accountId, from, to, categoryIds).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
