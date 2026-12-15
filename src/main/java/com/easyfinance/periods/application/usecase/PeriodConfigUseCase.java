package com.easyfinance.periods.application.usecase;

import com.easyfinance.accounts.application.service.AccountAuthorizationService;
import com.easyfinance.periods.application.command.PeriodCommands.SetPeriodConfig;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort;
import com.easyfinance.periods.application.port.out.PeriodConfigRepositoryPort.StoredConfig;
import com.easyfinance.periods.application.response.PeriodResponses.ConfigItem;
import com.easyfinance.periods.application.response.PeriodResponses.PeriodConfigView;
import com.easyfinance.periods.application.service.PeriodResolutionService;
import com.easyfinance.periods.application.service.PeriodViews;
import com.easyfinance.periods.domain.CycleConfig;
import com.easyfinance.periods.domain.PeriodConfigRules;
import com.easyfinance.periods.domain.PeriodResolver;
import com.easyfinance.periods.domain.ResolvedPeriod;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.application.CurrentUser;
import com.easyfinance.shared.application.CurrentUserProvider;
import com.easyfinance.shared.application.audit.AuditEvent;
import com.easyfinance.shared.application.audit.AuditEventPort;
import com.easyfinance.shared.domain.BusinessRuleViolationException;
import com.easyfinance.shared.domain.UnauthorizedOperationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-account financial cycle configuration (EF-07). Writing a validity NEVER touches budgets or any transaction date: it only changes how
 * future periods are resolved. Rules (A.1.6): the validity must take effect on a label strictly after the operative label of the business day
 * (America/Bogota) and its first cycle must open after the business day, so no elapsed or closed period is ever reinterpreted; at most one
 * validity is pending (a new one replaces it); idempotent by content.
 */
@Service
public class PeriodConfigUseCase implements PeriodConfigPort {

    public static final String SET = "ACCOUNT_PERIOD_CONFIG_SET";
    public static final String REPLACED = "ACCOUNT_PERIOD_CONFIG_REPLACED";
    private static final String AGGREGATE = "ACCOUNT_PERIOD_CONFIG";

    private final CurrentUserProvider currentUserProvider;
    private final AccountAuthorizationService authorization;
    private final PeriodConfigRepositoryPort repository;
    private final BusinessClock clock;
    private final AuditEventPort audit;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.easyfinance.periods.application.service.PeriodModelGuard modelGuard;

    public PeriodConfigUseCase(CurrentUserProvider currentUserProvider, AccountAuthorizationService authorization,
                               PeriodConfigRepositoryPort repository, BusinessClock clock, AuditEventPort audit) {
        this.currentUserProvider = currentUserProvider;
        this.authorization = authorization;
        this.repository = repository;
        this.clock = clock;
        this.audit = audit;
    }

    @Override
    @Transactional(readOnly = true)
    public PeriodConfigView get(Long accountId) {
        authorization.requireActiveMember(accountId, user().participantId());
        return view(accountId, repository.findByAccount(accountId));
    }

    @Override
    @Transactional
    public PeriodConfigView set(SetPeriodConfig command) {
        if (modelGuard != null) modelGuard.requireLegacyEntrypoint();
        CurrentUser user = user();
        authorization.requireActiveAdminForActiveAccount(command.accountId(), user.participantId());
        if (command.cycleStartDay() == null) {
            throw new BusinessRuleViolationException("PERIOD_CONFIG_INVALID_DAY", "Cycle start day must be between 1 and 28.");
        }
        int day = CycleConfig.requireDay(command.cycleStartDay());
        YearMonth label = PeriodConfigRules.requireLabel(command.effectiveYear(), command.effectiveMonth(), "PERIOD_CONFIG_INVALID_PERIOD");
        Long accountId = command.accountId();

        repository.lockAccount(accountId);
        List<StoredConfig> stored = repository.findByAccount(accountId);
        // idempotent by content: the same validity already stored (pending or started) means nothing to do
        if (stored.stream().anyMatch(s -> s.cycleStartDay() == day && s.effectiveYear() == label.getYear() && s.effectiveMonth() == label.getMonthValue())) {
            return view(accountId, stored);
        }

        LocalDate today = clock.today();
        List<CycleConfig> all = PeriodResolutionService.toConfigs(stored);
        List<CycleConfig> started = PeriodConfigRules.started(all, today);
        CycleConfig requested = new CycleConfig(label, day);
        YearMonth currentLabel = PeriodResolver.operative(started).labelOf(today);
        if (!label.isAfter(currentLabel) || !PeriodConfigRules.firstDay(requested).isAfter(today)) {
            throw new BusinessRuleViolationException("PERIOD_CONFIG_EFFECTIVE_IN_PAST",
                    "The validity must take effect on a cycle strictly after the current one and open after today (" + today + ", current cycle " + currentLabel + ").");
        }

        List<StoredConfig> pending = stored.stream().filter(s -> PeriodConfigRules.isPending(
                new CycleConfig(YearMonth.of(s.effectiveYear(), s.effectiveMonth()), s.cycleStartDay()), today)).toList();
        boolean redundant = PeriodResolver.operative(started).startDay(label) == day;
        if (pending.isEmpty() && redundant) {
            return view(accountId, stored); // same start day already in force at that label: nothing to record
        }
        List<CycleConfig> resulting = new java.util.ArrayList<>(started);
        if (!redundant) {
            resulting.add(requested);
        }
        rejectIfItWouldUndoAnAdaptation(accountId, resulting);
        for (StoredConfig p : pending) {
            repository.delete(accountId, p.id());
        }
        StoredConfig inserted = redundant ? null : repository.insert(accountId, day, label.getYear(), label.getMonthValue(), user.userId());
        if (pending.isEmpty()) {
            audit.record(new AuditEvent(SET, AGGREGATE, inserted.id(), accountId, user.userId(), user.participantId(),
                    meta(label, day, today), null, state(inserted)));
        } else {
            StoredConfig before = pending.getFirst();
            audit.record(new AuditEvent(REPLACED, AGGREGATE, inserted == null ? before.id() : inserted.id(), accountId, user.userId(), user.participantId(),
                    meta(label, day, today), state(before), inserted == null ? null : state(inserted)));
        }
        return view(accountId, repository.findByAccount(accountId));
    }

    /**
     * COR-04B: once budgets were adapted to a validity, a configuration that would resolve ANY of them to a different type/range (replacing or reverting the
     * pending validity, or one that starts earlier than an adapted label) is rejected. Rule: for every budget listed in an applied adaptation of the account,
     * the operative resolver of the RESULTING configuration (started validities + the requested one) must give exactly its stored type and range.
     * Accounts without applied adaptations are not affected.
     */
    private void rejectIfItWouldUndoAnAdaptation(Long accountId, List<CycleConfig> resulting) {
        List<PeriodConfigRepositoryPort.AdaptedBudget> adapted = repository.findAdaptedBudgets(accountId);
        if (adapted.isEmpty()) {
            return;
        }
        PeriodResolver resolver = PeriodResolver.operative(resulting);
        for (PeriodConfigRepositoryPort.AdaptedBudget b : adapted) {
            ResolvedPeriod target = resolver.resolve(YearMonth.of(b.year(), b.month()));
            if (!target.type().name().equals(b.periodType()) || !target.sameRange(b.periodStart(), b.periodEnd())) {
                throw new BusinessRuleViolationException("PERIOD_CONFIG_CONFLICTS_WITH_ADAPTED_BUDGETS",
                        "The configuration would change the range of budget " + b.year() + "-" + String.format("%02d", b.month()) + " (" + b.periodStart() + ".." + b.periodEnd()
                                + "), which was already adapted; adapted budgets must keep matching the operative configuration.");
            }
        }
    }

    private PeriodConfigView view(Long accountId, List<StoredConfig> stored) {
        LocalDate today = clock.today();
        ResolvedPeriod current = PeriodResolver.operative(PeriodResolutionService.toConfigs(stored)).resolveDate(today);
        List<ConfigItem> history = stored.stream().filter(s -> !isPending(s, today)).map(PeriodViews::item).toList();
        ConfigItem pending = stored.stream().filter(s -> isPending(s, today)).findFirst().map(PeriodViews::item).orElse(null);
        return new PeriodConfigView(accountId, current.type().name(), today, PeriodViews.view(current), history, pending);
    }

    private static boolean isPending(StoredConfig s, LocalDate today) {
        return PeriodConfigRules.isPending(new CycleConfig(YearMonth.of(s.effectiveYear(), s.effectiveMonth()), s.cycleStartDay()), today);
    }

    private static Map<String, Object> state(StoredConfig c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("configId", c.id());
        map.put("cycleStartDay", c.cycleStartDay());
        map.put("effectiveYear", c.effectiveYear());
        map.put("effectiveMonth", c.effectiveMonth());
        return map;
    }

    private static Map<String, Object> meta(YearMonth label, int day, LocalDate today) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("requestedCycleStartDay", day);
        map.put("requestedEffective", label.toString());
        map.put("businessDate", today.toString());
        return map;
    }

    private CurrentUser user() {
        return currentUserProvider.currentUser().filter(CurrentUser::authenticated)
                .orElseThrow(() -> new UnauthorizedOperationException("UNAUTHENTICATED", "Authentication is required."));
    }
}
